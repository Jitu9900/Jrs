import type { DownloadTask, SavedDownload } from '../types';
import { appendTokenToUrl } from './courseParser';
import { getWifiOnlyPref, isCellularConnection } from './cacheStore';

const DB_NAME = 'jrs_mantra_offline_db';
const DB_VERSION = 1;
const STORE_BLOBS = 'blobs';
const STORE_META = 'meta';

const TASKS_STORAGE_KEY = 'jrs_mantra_download_tasks_v1';

interface BlobRecord {
  id: string;
  blob: Blob;
}

type Listener = (tasks: DownloadTask[], saved: SavedDownload[]) => void;

function openDb(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open(DB_NAME, DB_VERSION);
    request.onupgradeneeded = () => {
      const db = request.result;
      if (!db.objectStoreNames.contains(STORE_BLOBS)) {
        db.createObjectStore(STORE_BLOBS, { keyPath: 'id' });
      }
      if (!db.objectStoreNames.contains(STORE_META)) {
        db.createObjectStore(STORE_META, { keyPath: 'id' });
      }
    };
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error || new Error('Unable to open offline storage'));
  });
}

async function idbPutSaved(meta: SavedDownload, blob: Blob): Promise<void> {
  const db = await openDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction([STORE_META, STORE_BLOBS], 'readwrite');
    tx.objectStore(STORE_META).put(meta);
    tx.objectStore(STORE_BLOBS).put({ id: meta.id, blob } satisfies BlobRecord);
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error || new Error('Could not save file offline'));
  });
}

async function idbGetAllMeta(): Promise<SavedDownload[]> {
  try {
    const db = await openDb();
    return await new Promise((resolve, reject) => {
      const tx = db.transaction(STORE_META, 'readonly');
      const req = tx.objectStore(STORE_META).getAll();
      req.onsuccess = () => {
        const list = (req.result || []) as SavedDownload[];
        list.sort((a, b) => b.savedAt - a.savedAt);
        resolve(list);
      };
      req.onerror = () => reject(req.error);
    });
  } catch {
    return [];
  }
}

export async function getOfflineBlob(id: string): Promise<Blob | null> {
  try {
    const db = await openDb();
    return await new Promise((resolve, reject) => {
      const tx = db.transaction(STORE_BLOBS, 'readonly');
      const req = tx.objectStore(STORE_BLOBS).get(id);
      req.onsuccess = () => {
        const record = req.result as BlobRecord | undefined;
        resolve(record?.blob || null);
      };
      req.onerror = () => reject(req.error);
    });
  } catch {
    return null;
  }
}

async function idbDeleteSaved(id: string): Promise<void> {
  const db = await openDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction([STORE_META, STORE_BLOBS], 'readwrite');
    tx.objectStore(STORE_META).delete(id);
    tx.objectStore(STORE_BLOBS).delete(id);
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error);
  });
}

interface ActiveRun {
  controller: AbortController;
  paused: boolean;
  cancelled: boolean;
  // Saved state for HLS resume
  hlsSegments?: string[];
  hlsChunks?: Uint8Array[];
  hlsNextIndex?: number;
  hlsBytes?: number;
}

class DownloadManager {
  private tasks: DownloadTask[] = [];
  private saved: SavedDownload[] = [];
  private listeners = new Set<Listener>();
  private activeRuns = new Map<string, ActiveRun>();
  private initialized = false;
  private pumpRunning = false;

  async init(): Promise<void> {
    if (this.initialized) return;
    this.initialized = true;
    this.tasks = this.loadPersistedTasks();
    this.saved = await idbGetAllMeta();
    this.emit();
    this.pumpQueue();
  }

  subscribe(listener: Listener): () => void {
    this.listeners.add(listener);
    listener([...this.tasks], [...this.saved]);
    return () => {
      this.listeners.delete(listener);
    };
  }

  getTasks(): DownloadTask[] {
    return [...this.tasks];
  }

  getSaved(): SavedDownload[] {
    return [...this.saved];
  }

  getSavedByItemId(itemId: string): SavedDownload | undefined {
    return this.saved.find((s) => s.itemId === itemId);
  }

  private loadPersistedTasks(): DownloadTask[] {
    try {
      const raw = localStorage.getItem(TASKS_STORAGE_KEY);
      if (!raw) return [];
      const parsed = JSON.parse(raw) as DownloadTask[];
      if (!Array.isArray(parsed)) return [];
      return parsed.map((task) =>
        task.status === 'downloading'
          ? { ...task, status: 'paused', statusDetail: 'Paused on reload', speedBps: 0 }
          : task,
      );
    } catch {
      return [];
    }
  }

  private persistTasks(): void {
    try {
      // Keep recent completed/failed plus all active tasks
      const trimmed = this.tasks.slice(0, 40);
      localStorage.setItem(TASKS_STORAGE_KEY, JSON.stringify(trimmed));
    } catch {
      // ignore
    }
  }

  private emit(): void {
    this.persistTasks();
    const tasksSnap = [...this.tasks];
    const savedSnap = [...this.saved];
    this.listeners.forEach((fn) => fn(tasksSnap, savedSnap));
  }

  private updateTask(id: string, patch: Partial<DownloadTask>): void {
    const idx = this.tasks.findIndex((t) => t.id === id);
    if (idx < 0) return;
    this.tasks[idx] = { ...this.tasks[idx], ...patch, updatedAt: Date.now() };
    this.emit();
  }

  enqueue(input: {
    itemId: string;
    title: string;
    course: string;
    url: string;
    token: string;
    fileName: string;
    isPdf: boolean;
    format: 'pdf' | 'mp4' | 'hls' | 'dash';
  }): DownloadTask {
    const existing = this.tasks.find(
      (t) =>
        t.itemId === input.itemId &&
        (t.status === 'queued' || t.status === 'downloading' || t.status === 'paused'),
    );
    if (existing) {
      if (existing.status === 'paused') {
        this.resume(existing.id);
      }
      return existing;
    }

    const now = Date.now();
    const task: DownloadTask = {
      id: `dl_${now}_${Math.random().toString(36).slice(2, 7)}`,
      ...input,
      status: input.format === 'dash' ? 'failed' : 'queued',
      progress: 0,
      receivedBytes: 0,
      totalBytes: 0,
      speedBps: 0,
      statusDetail:
        input.format === 'dash'
          ? 'DASH offline remuxing requires native FFmpeg'
          : 'Waiting in queue',
      error:
        input.format === 'dash'
          ? 'Browser preview cannot remux DASH (.mpd) manifests offline. Stream online instead.'
          : undefined,
      createdAt: now,
      updatedAt: now,
    };

    this.tasks = [task, ...this.tasks];
    this.emit();
    this.pumpQueue();
    return task;
  }

  pause(id: string): void {
    const task = this.tasks.find((t) => t.id === id);
    if (!task) return;
    const run = this.activeRuns.get(id);
    if (run) {
      run.paused = true;
      run.controller.abort();
    }
    if (task.status === 'queued' || task.status === 'downloading') {
      this.updateTask(id, {
        status: 'paused',
        speedBps: 0,
        statusDetail: 'Paused',
      });
    }
  }

  resume(id: string): void {
    const task = this.tasks.find((t) => t.id === id);
    if (!task || task.format === 'dash') return;
    if (task.status === 'paused' || task.status === 'failed' || task.status === 'cancelled') {
      this.updateTask(id, {
        status: 'queued',
        error: undefined,
        statusDetail: 'Queued to resume',
      });
      this.pumpQueue();
    }
  }

  cancel(id: string): void {
    const run = this.activeRuns.get(id);
    if (run) {
      run.cancelled = true;
      run.controller.abort();
      this.activeRuns.delete(id);
    }
    const task = this.tasks.find((t) => t.id === id);
    if (!task) return;
    if (task.status === 'downloading' || task.status === 'queued' || task.status === 'paused') {
      this.updateTask(id, {
        status: 'cancelled',
        speedBps: 0,
        statusDetail: 'Cancelled',
      });
    } else {
      this.tasks = this.tasks.filter((t) => t.id !== id);
      this.emit();
    }
  }

  removeTask(id: string): void {
    const run = this.activeRuns.get(id);
    if (run) {
      run.cancelled = true;
      run.controller.abort();
      this.activeRuns.delete(id);
    }
    this.tasks = this.tasks.filter((t) => t.id !== id);
    this.emit();
  }

  clearFinishedTasks(): void {
    this.tasks = this.tasks.filter(
      (t) => t.status === 'queued' || t.status === 'downloading' || t.status === 'paused',
    );
    this.emit();
  }

  async deleteSaved(id: string): Promise<void> {
    await idbDeleteSaved(id);
    this.saved = this.saved.filter((s) => s.id !== id);
    this.emit();
  }

  private pumpQueue(): void {
    if (this.pumpRunning) return;
    const isDownloading = this.tasks.some((t) => t.status === 'downloading');
    if (isDownloading) return;

    const next = [...this.tasks].reverse().find((t) => t.status === 'queued');
    if (!next) return;

    if (getWifiOnlyPref() && isCellularConnection()) {
      this.updateTask(next.id, {
        status: 'paused',
        statusDetail: 'Waiting for Wi-Fi connection',
      });
      return;
    }

    this.pumpRunning = true;
    void this.runTask(next).finally(() => {
      this.pumpRunning = false;
      this.pumpQueue();
    });
  }

  private async runTask(task: DownloadTask): Promise<void> {
    const existingRun = this.activeRuns.get(task.id);
    const controller = new AbortController();
    const run: ActiveRun = {
      controller,
      paused: false,
      cancelled: false,
      hlsSegments: existingRun?.hlsSegments,
      hlsChunks: existingRun?.hlsChunks,
      hlsNextIndex: existingRun?.hlsNextIndex,
      hlsBytes: existingRun?.hlsBytes,
    };
    this.activeRuns.set(task.id, run);

    this.updateTask(task.id, {
      status: 'downloading',
      error: undefined,
      statusDetail: task.format === 'hls' ? 'Loading stream playlist' : 'Connecting',
    });

    try {
      const blob =
        task.format === 'hls'
          ? await this.downloadHls(task, run)
          : await this.downloadDirect(task, run);

      if (run.paused || run.cancelled) return;
      if (!blob || blob.size === 0) {
        throw new Error('Downloaded file is empty');
      }

      const savedId = `saved_${task.itemId}`;
      const meta: SavedDownload = {
        id: savedId,
        itemId: task.itemId,
        title: task.title,
        course: task.course,
        fileName: task.fileName,
        isPdf: task.isPdf,
        mimeType:
          blob.type ||
          (task.isPdf
            ? 'application/pdf'
            : task.format === 'hls'
              ? 'video/mp2t'
              : 'video/mp4'),
        sizeBytes: blob.size,
        savedAt: Date.now(),
        sourceUrl: task.url,
      };

      await idbPutSaved(meta, blob);
      this.saved = [meta, ...this.saved.filter((s) => s.id !== savedId)];
      this.activeRuns.delete(task.id);
      this.updateTask(task.id, {
        status: 'completed',
        progress: 100,
        receivedBytes: blob.size,
        totalBytes: blob.size,
        speedBps: 0,
        statusDetail: 'Saved offline',
      });
    } catch (err) {
      if (run.paused) {
        // Keep run state for HLS segment resumption
        return;
      }
      if (run.cancelled) {
        this.activeRuns.delete(task.id);
        return;
      }
      this.activeRuns.delete(task.id);
      const message = err instanceof Error ? err.message : 'Download failed';
      this.updateTask(task.id, {
        status: 'failed',
        speedBps: 0,
        statusDetail: 'Failed',
        error: message,
      });
    }
  }

  private async downloadDirect(task: DownloadTask, run: ActiveRun): Promise<Blob> {
    const params = new URLSearchParams({ url: task.url });
    if (task.token) params.set('token', task.token);
    const res = await fetch(`/api/proxy?${params.toString()}`, {
      signal: run.controller.signal,
      cache: 'no-store',
    });

    if (!res.ok) {
      throw new Error(`HTTP ${res.status}`);
    }

    const totalHeader = Number(res.headers.get('content-length') || 0);
    const contentType =
      res.headers.get('content-type') || (task.isPdf ? 'application/pdf' : 'video/mp4');

    if (!res.body) {
      const buf = await res.arrayBuffer();
      return new Blob([buf], { type: contentType });
    }

    const reader = res.body.getReader();
    const chunks: Uint8Array[] = [];
    let received = 0;
    let lastTick = performance.now();
    let lastBytes = 0;

    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      chunks.push(value);
      received += value.byteLength;

      const now = performance.now();
      if (now - lastTick >= 220) {
        const dtSec = Math.max(0.05, (now - lastTick) / 1000);
        const speedBps = (received - lastBytes) / dtSec;
        lastTick = now;
        lastBytes = received;

        const pct =
          totalHeader > 0 ? Math.min(99, Math.round((received / totalHeader) * 99)) : 0;
        this.updateTask(task.id, {
          progress: pct,
          receivedBytes: received,
          totalBytes: totalHeader,
          speedBps,
          statusDetail: task.isPdf ? 'Downloading PDF' : 'Downloading video',
        });
      }
    }

    return new Blob(chunks as BlobPart[], { type: contentType });
  }

  private async fetchPlaylistText(url: string, token: string, signal: AbortSignal): Promise<string> {
    const target = appendTokenToUrl(url, token);
    const params = new URLSearchParams({ url: target });
    if (token) params.set('token', token);
    const res = await fetch(`/api/proxy?${params.toString()}`, { signal, cache: 'no-store' });
    if (!res.ok) throw new Error(`Playlist HTTP ${res.status}`);
    return res.text();
  }

  private async downloadHls(task: DownloadTask, run: ActiveRun): Promise<Blob> {
    let segments = run.hlsSegments;
    let chunks = run.hlsChunks;
    let nextIndex = run.hlsNextIndex ?? 0;
    let totalBytes = run.hlsBytes ?? 0;

    if (!segments || !chunks) {
      let playlistUrl = appendTokenToUrl(task.url, task.token);
      let playlist = await this.fetchPlaylistText(playlistUrl, task.token, run.controller.signal);

      // Select highest bandwidth variant if master playlist
      if (playlist.includes('#EXT-X-STREAM-INF')) {
        const lines = playlist.split(/\r?\n/);
        let bestBw = -1;
        let bestUri = '';
        for (let i = 0; i < lines.length; i += 1) {
          const line = lines[i].trim();
          if (line.startsWith('#EXT-X-STREAM-INF')) {
            const bwMatch = line.match(/BANDWIDTH=(\d+)/);
            const bw = bwMatch ? Number.parseInt(bwMatch[1], 10) : 0;
            for (let j = i + 1; j < lines.length; j += 1) {
              const candidate = lines[j].trim();
              if (candidate && !candidate.startsWith('#')) {
                if (bw >= bestBw) {
                  bestBw = bw;
                  bestUri = candidate;
                }
                break;
              }
            }
          }
        }
        if (!bestUri) throw new Error('No HLS video variant found');
        playlistUrl = new URL(bestUri, playlistUrl).toString();
        playlist = await this.fetchPlaylistText(playlistUrl, task.token, run.controller.signal);
      }

      segments = playlist
        .split(/\r?\n/)
        .map((l) => l.trim())
        .filter((l) => l.length > 0 && !l.startsWith('#'))
        .map((l) => appendTokenToUrl(new URL(l, playlistUrl).toString(), task.token));

      if (segments.length === 0) {
        throw new Error('No HLS segments found in playlist');
      }

      chunks = [];
      nextIndex = 0;
      totalBytes = 0;
      run.hlsSegments = segments;
      run.hlsChunks = chunks;
      run.hlsNextIndex = 0;
      run.hlsBytes = 0;
    }

    let lastTick = performance.now();
    let lastBytes = totalBytes;

    for (let i = nextIndex; i < segments.length; i += 1) {
      if (run.paused || run.cancelled) {
        run.hlsNextIndex = i;
        run.hlsBytes = totalBytes;
        throw new DOMException('Aborted', 'AbortError');
      }

      const segUrl = segments[i];
      const params = new URLSearchParams({ url: segUrl });
      if (task.token) params.set('token', task.token);

      const res = await fetch(`/api/proxy?${params.toString()}`, {
        signal: run.controller.signal,
        cache: 'no-store',
      });
      if (!res.ok) throw new Error(`Segment ${i + 1} HTTP ${res.status}`);

      const buf = new Uint8Array(await res.arrayBuffer());
      chunks.push(buf);
      totalBytes += buf.byteLength;
      run.hlsNextIndex = i + 1;
      run.hlsBytes = totalBytes;

      const now = performance.now();
      if (now - lastTick >= 200 || i === segments.length - 1) {
        const dtSec = Math.max(0.05, (now - lastTick) / 1000);
        const speedBps = (totalBytes - lastBytes) / dtSec;
        lastTick = now;
        lastBytes = totalBytes;

        const pct = Math.min(99, Math.round(((i + 1) / segments.length) * 99));
        const estimatedTotal = Math.round((totalBytes / (i + 1)) * segments.length);
        this.updateTask(task.id, {
          progress: pct,
          receivedBytes: totalBytes,
          totalBytes: estimatedTotal,
          speedBps,
          statusDetail: `Video segment ${i + 1} of ${segments.length}`,
        });
      }
    }

    return new Blob(chunks as BlobPart[], { type: 'video/mp2t' });
  }
}

export const downloadManager = new DownloadManager();
