import type { CourseCacheEntry, LectureGroup, MediaItem } from '../types';

const TOKEN_RE = /edge-cache-token=([^&\s]+)/i;
const UNIT_RE = /(?:unit|u)\s*[-_:#]*0*(\d+)/i;
const LEC_RE = /(?:lecture|lect|lec|lesson)\s*[-_:#]*0*(\d+)/i;

export function extractToken(url: string): string {
  const match = url.match(TOKEN_RE);
  return match ? match[1] : '';
}

export function baseDirOf(url: string): string {
  const withoutQuery = url.split('?')[0];
  const idx = withoutQuery.lastIndexOf('/');
  return idx >= 0 ? withoutQuery.slice(0, idx) : '';
}

export function safeName(input: string): string {
  const cleaned = input
    .replace(/[\\/:*?"<>|]+/g, '_')
    .replace(/\s+/g, ' ')
    .replace(/^[ ._]+|[ ._]+$/g, '')
    .slice(0, 100);
  return cleaned || 'download';
}

export function normalizeTitle(input: string): string {
  return input
    .toLowerCase()
    .replace(/\[(pdf|video)\]/gi, '')
    .replace(/\.(pdf|mp4|m3u8|mpd)$/i, '')
    .replace(/\b(pdf|video)\b/g, '')
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();
}

export function displayCourseTitle(rawName: string): string {
  return rawName.replace(/\.txt$/i, '').replace(/_/g, ' ').trim();
}

export function detectFormat(url: string): 'pdf' | 'mp4' | 'hls' | 'dash' | null {
  const cleanUrl = url.split('?')[0].toLowerCase();
  if (cleanUrl.endsWith('.pdf')) return 'pdf';
  if (cleanUrl.endsWith('.m3u8')) return 'hls';
  if (cleanUrl.endsWith('.mpd')) return 'dash';
  if (cleanUrl.endsWith('.mp4')) return 'mp4';
  return null;
}

export function buildMediaFileName(title: string, format: 'pdf' | 'mp4' | 'hls' | 'dash'): string {
  const ext = format === 'pdf' ? 'pdf' : format === 'hls' ? 'ts' : 'mp4';
  return `${safeName(title)}.${ext}`;
}

export function stableItemId(course: string, url: string): string {
  const raw = `${course}::${url.split('?')[0]}`;
  let hash = 5381;
  for (let i = 0; i < raw.length; i += 1) {
    hash = ((hash << 5) + hash + raw.charCodeAt(i)) >>> 0;
  }
  return `jrs_${hash.toString(36)}`;
}

export function parseCourseTxt(
  courseName: string,
  rawUrl: string,
  text: string,
): CourseCacheEntry {
  const items: MediaItem[] = [];
  const seen = new Set<string>();
  const tokens: Record<string, string> = {};
  const allFolders = new Set<string>();
  let videoCount = 0;
  let pdfCount = 0;

  const lines = text.split(/\r?\n/);
  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (!line) continue;

    const urlMatch = line.match(/https?:\/\/\S+/i);
    if (!urlMatch || urlMatch.index === undefined) continue;

    const url = urlMatch[0].replace(/[)\]},;]+$/, '');
    if (seen.has(url)) continue;

    const format = detectFormat(url);
    if (!format) continue;
    seen.add(url);

    const isPdf = format === 'pdf';
    if (isPdf) pdfCount += 1;
    else videoCount += 1;

    const prefix = line.slice(0, urlMatch.index).trim().replace(/:+$/, '').trim();
    const open = prefix.indexOf('[');
    const close = prefix.indexOf(']');

    const pathText = open >= 0 && close > open ? prefix.slice(open + 1, close) : '';
    const titleText =
      close >= 0 ? prefix.slice(close + 1).trim().replace(/^[:\-|]+\s*/, '') : prefix;

    const folderPath = pathText
      .split(/\s*(?:→|->|\/)\s*/)
      .map((part) => part.trim())
      .filter((part) => part.length > 0 && part.toLowerCase() !== 'home');

    if (folderPath.length > 0) {
      let running = '';
      for (const seg of folderPath) {
        running = running ? `${running}/${seg}` : seg;
        allFolders.add(running);
      }
    }

    const fallbackTitle = url.split('?')[0].split('/').pop() || 'Lesson';
    const cleanedTitle =
      titleText
        .replace(/\s*\[(?:PDF|VIDEO)\]\s*$/i, '')
        .replace(/\s*[✓✔]\s*done\s*$/i, '')
        .replace(/\s{2,}/g, ' ')
        .trim() || fallbackTitle;

    if (!isPdf) {
      const tok = extractToken(url);
      if (tok) tokens[baseDirOf(url)] = tok;
    }

    const unitMatch = cleanedTitle.match(UNIT_RE);
    const lecMatch = cleanedTitle.match(LEC_RE);
    const unit = unitMatch?.[1]
      ? `Unit ${unitMatch[1].padStart(2, '0')}`
      : folderPath[folderPath.length - 1] || 'General';
    const lectureNo = lecMatch?.[1] ? Number.parseInt(lecMatch[1], 10) : 999;
    const subject = folderPath[0] || 'General';

    items.push({
      id: stableItemId(courseName, url),
      course: courseName,
      subject,
      unit,
      lectureNo: Number.isNaN(lectureNo) ? 999 : lectureNo,
      title: cleanedTitle,
      url,
      isPdf,
      folderPath,
      fileName: buildMediaFileName(cleanedTitle, format),
      format,
    });
  }

  return {
    courseName,
    rawUrl,
    items,
    tokens,
    folderCount: allFolders.size,
    videoCount,
    pdfCount,
    fetchedAt: Date.now(),
  };
}

export function tokenForUrl(url: string, tokens: Record<string, string>): string {
  return extractToken(url) || tokens[baseDirOf(url)] || '';
}

export function buildStreamProxyUrl(url: string, token: string, format: 'pdf' | 'mp4' | 'hls' | 'dash'): string {
  const params = new URLSearchParams({ url });
  if (token) params.set('token', token);
  if (format === 'hls') return `/api/hls?${params.toString()}`;
  return `/api/proxy?${params.toString()}`;
}

export function appendTokenToUrl(url: string, token: string): string {
  if (!token) return url;
  try {
    const parsed = new URL(url);
    if (!parsed.searchParams.has('edge-cache-token')) {
      parsed.searchParams.set('edge-cache-token', token);
    }
    return parsed.toString();
  } catch {
    return url;
  }
}

export function arraysEqual(a: string[], b: string[]): boolean {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i += 1) {
    if (a[i] !== b[i]) return false;
  }
  return true;
}

export function getChildFolders(
  items: MediaItem[],
  path: string[],
): Array<{ name: string; fileCount: number; videoCount: number; pdfCount: number }> {
  const map = new Map<string, { fileCount: number; videoCount: number; pdfCount: number }>();

  for (const item of items) {
    if (item.folderPath.length <= path.length) continue;
    let matches = true;
    for (let i = 0; i < path.length; i += 1) {
      if (item.folderPath[i] !== path[i]) {
        matches = false;
        break;
      }
    }
    if (!matches) continue;

    const child = item.folderPath[path.length];
    const current = map.get(child) || { fileCount: 0, videoCount: 0, pdfCount: 0 };
    current.fileCount += 1;
    if (item.isPdf) current.pdfCount += 1;
    else current.videoCount += 1;
    map.set(child, current);
  }

  return Array.from(map.entries())
    .map(([name, counts]) => ({ name, ...counts }))
    .sort((a, b) => a.name.toLowerCase().localeCompare(b.name.toLowerCase()));
}

export function getLectureGroupsAt(items: MediaItem[], path: string[]): LectureGroup[] {
  const here = items.filter((item) => arraysEqual(item.folderPath, path));
  const grouped = new Map<string, MediaItem[]>();

  for (const item of here) {
    const key = normalizeTitle(item.title) || item.id;
    const list = grouped.get(key) || [];
    list.push(item);
    grouped.set(key, list);
  }

  return Array.from(grouped.entries())
    .map(([key, values]) => {
      const video = values.find((v) => !v.isPdf);
      const pdf = values.find((v) => v.isPdf);
      const base = video || pdf!;
      return {
        key,
        title: video?.title || base.title,
        video,
        pdf,
        unit: base.unit,
        subject: base.subject,
        lectureNo: base.lectureNo,
      };
    })
    .sort((a, b) => {
      const na = a.lectureNo === 999 ? Number.MAX_SAFE_INTEGER : a.lectureNo;
      const nb = b.lectureNo === 999 ? Number.MAX_SAFE_INTEGER : b.lectureNo;
      if (na !== nb) return na - nb;
      return a.title.toLowerCase().localeCompare(b.title.toLowerCase());
    });
}

export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B';
  if (bytes < 1024) return `${Math.round(bytes)} B`;
  const kb = bytes / 1024;
  if (kb < 1024) return `${kb < 10 ? kb.toFixed(1) : Math.round(kb)} KB`;
  const mb = kb / 1024;
  if (mb < 1024) return `${mb < 100 ? mb.toFixed(1) : mb.toFixed(0)} MB`;
  const gb = mb / 1024;
  return `${gb.toFixed(2)} GB`;
}

export function formatDuration(seconds: number): string {
  if (!Number.isFinite(seconds) || seconds < 0) return '0:00';
  const total = Math.floor(seconds);
  const hrs = Math.floor(total / 3600);
  const mins = Math.floor((total % 3600) / 60);
  const secs = total % 60;
  if (hrs > 0) {
    return `${hrs}:${String(mins).padStart(2, '0')}:${String(secs).padStart(2, '0')}`;
  }
  return `${mins}:${String(secs).padStart(2, '0')}`;
}

export function formatRelativeTime(timestamp: number): string {
  const deltaSec = Math.max(0, Math.floor((Date.now() - timestamp) / 1000));
  if (deltaSec < 45) return 'Just now';
  const mins = Math.floor(deltaSec / 60);
  if (mins < 60) return `${mins}m ago`;
  const hours = Math.floor(mins / 60);
  if (hours < 24) return `${hours}h ago`;
  const days = Math.floor(hours / 24);
  if (days < 7) return `${days}d ago`;
  return new Date(timestamp).toLocaleDateString(undefined, {
    month: 'short',
    day: 'numeric',
  });
}
