export interface CourseRepoFile {
  name: string;
  downloadUrl: string;
}

export interface MediaItem {
  id: string;
  course: string;
  subject: string;
  unit: string;
  lectureNo: number;
  title: string;
  url: string;
  isPdf: boolean;
  folderPath: string[];
  fileName: string;
  format: 'pdf' | 'mp4' | 'hls' | 'dash';
}

export interface LectureGroup {
  key: string;
  title: string;
  video?: MediaItem;
  pdf?: MediaItem;
  unit: string;
  subject: string;
  lectureNo: number;
}

export interface CourseCacheEntry {
  courseName: string;
  rawUrl: string;
  items: MediaItem[];
  tokens: Record<string, string>;
  folderCount: number;
  videoCount: number;
  pdfCount: number;
  fetchedAt: number;
}

export type DownloadStatus =
  | 'queued'
  | 'downloading'
  | 'paused'
  | 'completed'
  | 'failed'
  | 'cancelled';

export interface DownloadTask {
  id: string;
  itemId: string;
  title: string;
  course: string;
  url: string;
  token: string;
  fileName: string;
  isPdf: boolean;
  format: 'pdf' | 'mp4' | 'hls' | 'dash';
  status: DownloadStatus;
  progress: number;
  receivedBytes: number;
  totalBytes: number;
  speedBps: number;
  statusDetail: string;
  error?: string;
  createdAt: number;
  updatedAt: number;
}

export interface SavedDownload {
  id: string;
  itemId: string;
  title: string;
  course: string;
  fileName: string;
  isPdf: boolean;
  mimeType: string;
  sizeBytes: number;
  savedAt: number;
  sourceUrl: string;
}

export interface VideoProgress {
  itemId: string;
  title: string;
  course: string;
  url: string;
  token: string;
  isOffline: boolean;
  savedId?: string;
  positionSec: number;
  durationSec: number;
  playbackRate: number;
  updatedAt: number;
}

export interface PdfProgress {
  itemId: string;
  title: string;
  course: string;
  url: string;
  token: string;
  isOffline: boolean;
  savedId?: string;
  page: number;
  numPages: number;
  zoom: number;
  updatedAt: number;
}

export interface ActiveVideoSession {
  id: string;
  title: string;
  course: string;
  url: string;
  token: string;
  isOffline: boolean;
  savedId?: string;
  format: 'mp4' | 'hls' | 'dash';
}

export interface ActivePdfSession {
  id: string;
  title: string;
  course: string;
  url: string;
  token: string;
  isOffline: boolean;
  savedId?: string;
}

export type AppView =
  | { name: 'home' }
  | { name: 'course'; course: CourseRepoFile; initialPath?: string[] }
  | { name: 'downloads' };
