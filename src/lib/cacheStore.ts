import type {
  CourseCacheEntry,
  CourseRepoFile,
  PdfProgress,
  VideoProgress,
} from '../types';
import { parseCourseTxt } from './courseParser';

const CATALOG_CACHE_KEY = 'jrs_mantra_catalog_v1';
const COURSE_META_PREFIX = 'jrs_mantra_course_v1:';
const VIDEO_PROGRESS_KEY = 'jrs_mantra_video_progress_v1';
const PDF_PROGRESS_KEY = 'jrs_mantra_pdf_progress_v1';
const WIFI_ONLY_KEY = 'jrs_mantra_wifi_only_v1';

const CATALOG_TTL_MS = 10 * 60 * 1000;
const COURSE_TTL_MS = 30 * 60 * 1000;
const MAX_HISTORY_ITEMS = 24;

interface CatalogCacheRecord {
  courses: CourseRepoFile[];
  fetchedAt: number;
}

const memoryCatalog: { value: CatalogCacheRecord | null } = { value: null };
const memoryCourses = new Map<string, CourseCacheEntry>();
const inFlightCatalog: { promise: Promise<CourseRepoFile[]> | null } = { promise: null };
const inFlightCourses = new Map<string, Promise<CourseCacheEntry>>();

function safeGetJson<T>(key: string): T | null {
  try {
    const raw = localStorage.getItem(key);
    if (!raw) return null;
    return JSON.parse(raw) as T;
  } catch {
    return null;
  }
}

function safeSetJson(key: string, value: unknown): void {
  try {
    localStorage.setItem(key, JSON.stringify(value));
  } catch {
    // Storage quota full or unavailable — memory cache still works
  }
}

export function getCachedCatalog(): CatalogCacheRecord | null {
  if (memoryCatalog.value) return memoryCatalog.value;
  const disk = safeGetJson<CatalogCacheRecord>(CATALOG_CACHE_KEY);
  if (disk && Array.isArray(disk.courses)) {
    memoryCatalog.value = disk;
    return disk;
  }
  return null;
}

export function isCatalogFresh(record: CatalogCacheRecord | null): boolean {
  if (!record) return false;
  return Date.now() - record.fetchedAt < CATALOG_TTL_MS;
}

export async function fetchCatalog(force = false): Promise<CourseRepoFile[]> {
  if (!force) {
    const cached = getCachedCatalog();
    if (cached && isCatalogFresh(cached)) return cached.courses;
  }

  if (inFlightCatalog.promise) return inFlightCatalog.promise;

  const promise = (async () => {
    const res = await fetch('/api/courses', { cache: 'no-store' });
    const data = (await res.json().catch(() => ({}))) as {
      courses?: CourseRepoFile[];
      error?: string;
    };
    if (!res.ok) {
      throw new Error(data.error || `Course service returned HTTP ${res.status}`);
    }
    const courses = Array.isArray(data.courses) ? data.courses : [];
    const record: CatalogCacheRecord = { courses, fetchedAt: Date.now() };
    memoryCatalog.value = record;
    safeSetJson(CATALOG_CACHE_KEY, record);
    return courses;
  })().finally(() => {
    inFlightCatalog.promise = null;
  });

  inFlightCatalog.promise = promise;
  return promise;
}

export function getCachedCourse(courseUrl: string): CourseCacheEntry | null {
  const mem = memoryCourses.get(courseUrl);
  if (mem) return mem;
  const disk = safeGetJson<CourseCacheEntry>(COURSE_META_PREFIX + courseUrl);
  if (disk && Array.isArray(disk.items)) {
    memoryCourses.set(courseUrl, disk);
    return disk;
  }
  return null;
}

export function isCourseFresh(entry: CourseCacheEntry | null): boolean {
  if (!entry) return false;
  return Date.now() - entry.fetchedAt < COURSE_TTL_MS;
}

export async function fetchCourseMetadata(
  course: CourseRepoFile,
  force = false,
): Promise<CourseCacheEntry> {
  if (!force) {
    const cached = getCachedCourse(course.downloadUrl);
    if (cached && isCourseFresh(cached)) return cached;
  }

  const existing = inFlightCourses.get(course.downloadUrl);
  if (existing) return existing;

  const promise = (async () => {
    const params = new URLSearchParams({ url: course.downloadUrl });
    const res = await fetch(`/api/course-file?${params.toString()}`, {
      cache: 'no-store',
    });
    if (!res.ok) {
      const errBody = await res.json().catch(() => null);
      throw new Error(
        (errBody && typeof errBody.error === 'string' && errBody.error) ||
          `Course file returned HTTP ${res.status}`,
      );
    }
    const text = await res.text();
    const courseName = course.name.replace(/\.txt$/i, '');
    const parsed = parseCourseTxt(courseName, course.downloadUrl, text);
    memoryCourses.set(course.downloadUrl, parsed);
    safeSetJson(COURSE_META_PREFIX + course.downloadUrl, parsed);
    return parsed;
  })().finally(() => {
    inFlightCourses.delete(course.downloadUrl);
  });

  inFlightCourses.set(course.downloadUrl, promise);
  return promise;
}

export function shouldAvoidBackgroundPreload(): boolean {
  if (typeof navigator === 'undefined') return false;
  if (!navigator.onLine) return true;
  const conn = (
    navigator as Navigator & {
      connection?: { saveData?: boolean; effectiveType?: string };
    }
  ).connection;
  if (!conn) return false;
  if (conn.saveData) return true;
  if (conn.effectiveType === 'slow-2g' || conn.effectiveType === '2g') return true;
  return false;
}

export function preloadCoursesInBackground(
  courses: CourseRepoFile[],
  options: {
    signal?: AbortSignal;
    onCourseLoaded?: (url: string, entry: CourseCacheEntry) => void;
    onProgress?: (loaded: number, total: number) => void;
    concurrency?: number;
  } = {},
): void {
  const { signal, onCourseLoaded, onProgress, concurrency = 2 } = options;
  if (courses.length === 0) return;

  // Populate immediately with any cached entries
  let completed = 0;
  const queue: CourseRepoFile[] = [];

  for (const course of courses) {
    const cached = getCachedCourse(course.downloadUrl);
    if (cached) {
      onCourseLoaded?.(course.downloadUrl, cached);
      if (isCourseFresh(cached)) {
        completed += 1;
        continue;
      }
    }
    queue.push(course);
  }

  onProgress?.(completed, courses.length);
  if (queue.length === 0 || shouldAvoidBackgroundPreload()) return;

  let index = 0;
  const workers = Math.min(concurrency, queue.length);

  const runWorker = async () => {
    while (index < queue.length && !signal?.aborted) {
      const current = queue[index];
      index += 1;
      try {
        const entry = await fetchCourseMetadata(current, false);
        if (!signal?.aborted) {
          onCourseLoaded?.(current.downloadUrl, entry);
        }
      } catch {
        // Silent background preload failure; explicit open will show error if needed
      } finally {
        completed += 1;
        if (!signal?.aborted) {
          onProgress?.(Math.min(completed, courses.length), courses.length);
        }
      }
    }
  };

  for (let i = 0; i < workers; i += 1) {
    void runWorker();
  }
}

// --- Video & PDF Progress Persistence ---

export function getAllVideoProgress(): VideoProgress[] {
  const list = safeGetJson<VideoProgress[]>(VIDEO_PROGRESS_KEY);
  if (!Array.isArray(list)) return [];
  return list.sort((a, b) => b.updatedAt - a.updatedAt);
}

export function getVideoProgress(itemId: string): VideoProgress | null {
  return getAllVideoProgress().find((v) => v.itemId === itemId) || null;
}

export function saveVideoProgress(entry: VideoProgress): void {
  const existing = getAllVideoProgress().filter((v) => v.itemId !== entry.itemId);
  const next = [entry, ...existing].slice(0, MAX_HISTORY_ITEMS);
  safeSetJson(VIDEO_PROGRESS_KEY, next);
}

export function getAllPdfProgress(): PdfProgress[] {
  const list = safeGetJson<PdfProgress[]>(PDF_PROGRESS_KEY);
  if (!Array.isArray(list)) return [];
  return list.sort((a, b) => b.updatedAt - a.updatedAt);
}

export function getPdfProgress(itemId: string): PdfProgress | null {
  return getAllPdfProgress().find((p) => p.itemId === itemId) || null;
}

export function savePdfProgress(entry: PdfProgress): void {
  const existing = getAllPdfProgress().filter((p) => p.itemId !== entry.itemId);
  const next = [entry, ...existing].slice(0, MAX_HISTORY_ITEMS);
  safeSetJson(PDF_PROGRESS_KEY, next);
}

export function getWifiOnlyPref(): boolean {
  try {
    return localStorage.getItem(WIFI_ONLY_KEY) === 'true';
  } catch {
    return false;
  }
}

export function setWifiOnlyPref(enabled: boolean): void {
  try {
    localStorage.setItem(WIFI_ONLY_KEY, enabled ? 'true' : 'false');
  } catch {
    // ignore
  }
}

export function isCellularConnection(): boolean {
  if (typeof navigator === 'undefined') return false;
  const conn = (
    navigator as Navigator & { connection?: { type?: string } }
  ).connection;
  if (!conn || !conn.type) return false;
  return conn.type === 'cellular';
}
