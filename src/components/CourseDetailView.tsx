import React, { useMemo, useState } from 'react';
import {
  AlertCircle,
  ArrowLeft,
  CheckCircle2,
  ChevronRight,
  Download,
  FileText,
  Folder,
  Play,
  RefreshCw,
  Search,
  X,
} from 'lucide-react';
import type {
  CourseCacheEntry,
  CourseRepoFile,
  DownloadTask,
  MediaItem,
  SavedDownload,
} from '../types';
import {
  displayCourseTitle,
  getChildFolders,
  getLectureGroupsAt,
  tokenForUrl,
} from '../lib/courseParser';

interface CourseDetailViewProps {
  course: CourseRepoFile;
  data: CourseCacheEntry | null;
  loading: boolean;
  error: string | null;
  savedList: SavedDownload[];
  tasks: DownloadTask[];
  initialPath?: string[];
  onBackHome: () => void;
  onRefresh: () => void;
  onPlayVideo: (item: MediaItem, token: string, saved?: SavedDownload) => void;
  onOpenPdf: (item: MediaItem, token: string, saved?: SavedDownload) => void;
  onDownloadItem: (item: MediaItem, token: string) => void;
}

type TypeFilter = 'all' | 'video' | 'pdf';

export function CourseDetailView({
  course,
  data,
  loading,
  error,
  savedList,
  tasks,
  initialPath = [],
  onBackHome,
  onRefresh,
  onPlayVideo,
  onOpenPdf,
  onDownloadItem,
}: CourseDetailViewProps) {
  const [path, setPath] = useState<string[]>(initialPath);
  const [searchQuery, setSearchQuery] = useState('');
  const [typeFilter, setTypeFilter] = useState<TypeFilter>('all');

  const savedByItem = useMemo(() => {
    const map = new Map<string, SavedDownload>();
    savedList.forEach((s) => map.set(s.itemId, s));
    return map;
  }, [savedList]);

  const activeTaskByItem = useMemo(() => {
    const map = new Map<string, DownloadTask>();
    tasks.forEach((t) => {
      if (t.status === 'downloading' || t.status === 'queued' || t.status === 'paused') {
        map.set(t.itemId, t);
      }
    });
    return map;
  }, [tasks]);

  const childFolders = useMemo(() => {
    if (!data) return [];
    const list = getChildFolders(data.items, path);
    const q = searchQuery.trim().toLowerCase();
    if (!q) return list;
    return list.filter((f) => f.name.toLowerCase().includes(q));
  }, [data, path, searchQuery]);

  const lessons = useMemo(() => {
    if (!data) return [];
    const groups = getLectureGroupsAt(data.items, path);
    const q = searchQuery.trim().toLowerCase();
    return groups.filter((group) => {
      if (q && !group.title.toLowerCase().includes(q)) return false;
      if (typeFilter === 'video') return Boolean(group.video);
      if (typeFilter === 'pdf') return Boolean(group.pdf);
      return true;
    });
  }, [data, path, searchQuery, typeFilter]);

  const title = displayCourseTitle(course.name);
  const tokens = data?.tokens || {};

  const renderDownloadButton = (item: MediaItem, token: string) => {
    const saved = savedByItem.get(item.id);
    const active = activeTaskByItem.get(item.id);

    if (saved) {
      return (
        <span className="inline-flex items-center gap-1.5 px-2.5 py-1.5 text-xs font-medium text-[#0F766E] whitespace-nowrap shrink-0">
          <CheckCircle2 className="h-3.5 w-3.5" />
          Saved
        </span>
      );
    }

    if (active) {
      return (
        <span className="inline-flex items-center gap-1.5 px-2.5 py-1.5 text-xs font-mono font-medium text-[#1D4ED8] tabular-nums whitespace-nowrap shrink-0">
          {active.status === 'paused' ? 'Paused' : `${active.progress}%`}
        </span>
      );
    }

    return (
      <button
        type="button"
        onClick={() => onDownloadItem(item, token)}
        title={`Download ${item.title}`}
        className="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-3 py-1.5 text-xs font-medium text-[#131C2B] hover:border-[#0F766E] hover:text-[#0F766E] transition-colors whitespace-nowrap shrink-0 focus:outline-none focus-visible:ring-2 focus-visible:ring-[#0F766E]"
      >
        <Download className="h-3.5 w-3.5" />
        Save
      </button>
    );
  };

  return (
    <div className="mx-auto max-w-6xl px-4 py-8 sm:px-6 lg:px-8 space-y-6">
      {/* Header & Breadcrumbs */}
      <div className="space-y-4 border-b border-slate-200 pb-6">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <button
            type="button"
            onClick={() => {
              if (path.length > 0) {
                setPath((prev) => prev.slice(0, -1));
                setSearchQuery('');
              } else {
                onBackHome();
              }
            }}
            className="inline-flex items-center gap-1.5 text-sm font-medium text-[#1D4ED8] hover:text-[#1E40AF] transition-colors whitespace-nowrap shrink-0 focus:outline-none focus-visible:ring-2 focus-visible:ring-[#1D4ED8] rounded"
          >
            <ArrowLeft className="h-4 w-4" />
            {path.length > 0 ? 'Back' : 'All courses'}
          </button>

          <button
            type="button"
            onClick={onRefresh}
            disabled={loading}
            className="inline-flex items-center gap-1.5 text-xs font-medium text-[#66758C] hover:text-[#131C2B] disabled:opacity-60 whitespace-nowrap shrink-0 focus:outline-none focus-visible:ring-2 focus-visible:ring-[#1D4ED8] rounded"
          >
            <RefreshCw className={`h-3.5 w-3.5 ${loading ? 'animate-spin' : ''}`} />
            {loading ? 'Refreshing' : 'Refresh'}
          </button>
        </div>

        <div className="space-y-1.5">
          <h1 className="font-display text-2xl sm:text-3xl font-semibold tracking-tight text-[#131C2B]">
            {title}
          </h1>

          {/* Breadcrumb Trail */}
          <nav aria-label="Folder breadcrumbs" className="flex flex-wrap items-center gap-1.5 text-xs text-[#66758C]">
            <button
              type="button"
              onClick={() => setPath([])}
              className={`hover:text-[#1D4ED8] transition-colors ${
                path.length === 0 ? 'font-semibold text-[#131C2B]' : ''
              }`}
            >
              Course root
            </button>
            {path.map((segment, index) => {
              const isLast = index === path.length - 1;
              return (
                <React.Fragment key={`${segment}_${index}`}>
                  <ChevronRight className="h-3.5 w-3.5 text-[#94A3B8] shrink-0" />
                  <button
                    type="button"
                    onClick={() => setPath(path.slice(0, index + 1))}
                    className={`hover:text-[#1D4ED8] transition-colors truncate max-w-[200px] ${
                      isLast ? 'font-semibold text-[#131C2B]' : ''
                    }`}
                  >
                    {segment}
                  </button>
                </React.Fragment>
              );
            })}
            {data && (
              <>
                <span className="mx-1 text-[#94A3B8]" aria-hidden="true">
                  ·
                </span>
                <span className="tabular-nums">
                  {childFolders.length} folders
                  <span className="mx-1.5" aria-hidden="true">
                    ·
                  </span>
                  {lessons.length} lessons
                </span>
              </>
            )}
          </nav>
        </div>

        {/* Folder Toolbar: Search + Segmented Type Filter */}
        {data && data.items.length > 0 && (
          <div className="flex flex-col gap-3 pt-2 sm:flex-row sm:items-center sm:justify-between">
            <div className="relative w-full sm:max-w-xs">
              <Search className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-[#66758C]" />
              <input
                type="search"
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
                placeholder="Filter this folder"
                className="w-full rounded-lg border border-slate-300 bg-white py-2 pl-9 pr-8 text-sm text-[#131C2B] placeholder:text-[#66758C] focus:border-[#1D4ED8] focus:outline-none focus:ring-2 focus:ring-[#1D4ED8]/15"
              />
              {searchQuery && (
                <button
                  type="button"
                  aria-label="Clear folder filter"
                  onClick={() => setSearchQuery('')}
                  className="absolute right-2 top-1/2 -translate-y-1/2 p-1 text-[#66758C] hover:text-[#131C2B]"
                >
                  <X className="h-3.5 w-3.5" />
                </button>
              )}
            </div>

            <div className="inline-flex items-center gap-1 rounded-lg bg-slate-200/70 p-1 self-start">
              {(
                [
                  { id: 'all', label: 'All' },
                  { id: 'video', label: 'Videos' },
                  { id: 'pdf', label: 'PDFs' },
                ] as const
              ).map((tab) => (
                <button
                  key={tab.id}
                  type="button"
                  onClick={() => setTypeFilter(tab.id)}
                  className={`rounded-md px-3 py-1.5 text-xs font-medium transition-colors whitespace-nowrap shrink-0 ${
                    typeFilter === tab.id
                      ? 'bg-white text-[#131C2B] shadow-xs'
                      : 'text-[#4B586E] hover:text-[#131C2B]'
                  }`}
                >
                  {tab.label}
                </button>
              ))}
            </div>
          </div>
        )}
      </div>

      {/* Loading State (only when no cached data yet) */}
      {loading && !data && (
        <div className="space-y-3">
          {[0, 1, 2, 3].map((idx) => (
            <div key={idx} className="jrs-card rounded-xl p-4 h-16 animate-pulse bg-white" />
          ))}
        </div>
      )}

      {/* Error State */}
      {error && !data && (
        <div className="jrs-card rounded-xl p-8 text-center space-y-4">
          <div className="mx-auto flex h-11 w-11 items-center justify-center rounded-full bg-red-50 text-[#DC2626]">
            <AlertCircle className="h-5 w-5" />
          </div>
          <div className="space-y-1">
            <p className="font-semibold text-[#131C2B]">Unable to load this course</p>
            <p className="text-sm text-[#66758C]">{error}</p>
          </div>
          <button
            type="button"
            onClick={onRefresh}
            className="jrs-btn-primary inline-flex items-center gap-2 rounded-lg bg-[#1D4ED8] px-4 py-2 text-sm font-medium text-white hover:bg-[#1E40AF]"
          >
            <RefreshCw className="h-4 w-4" />
            Try again
          </button>
        </div>
      )}

      {/* Child Folders */}
      {data && childFolders.length > 0 && (
        <section className="space-y-3">
          <h2 className="text-xs font-semibold tracking-wide text-[#66758C]">Folders</h2>
          <div className="grid grid-cols-1 gap-3 md:grid-cols-2">
            {childFolders.map((folder) => (
              <button
                key={folder.name}
                type="button"
                onClick={() => {
                  setPath((prev) => [...prev, folder.name]);
                  setSearchQuery('');
                }}
                className="jrs-card jrs-card-interactive group flex items-center gap-4 rounded-xl p-4 text-left focus:outline-none focus-visible:ring-2 focus-visible:ring-[#1D4ED8]"
              >
                <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-lg bg-[#EFF4FF] text-[#1D4ED8]">
                  <Folder className="h-5 w-5" />
                </div>
                <div className="min-w-0 flex-1 space-y-0.5">
                  <p className="truncate text-[15px] font-semibold text-[#131C2B] group-hover:text-[#1D4ED8] transition-colors">
                    {folder.name}
                  </p>
                  <p className="text-xs text-[#66758C] tabular-nums">
                    {folder.fileCount} files
                    {folder.videoCount > 0 && (
                      <>
                        <span className="mx-1.5" aria-hidden="true">
                          ·
                        </span>
                        {folder.videoCount} videos
                      </>
                    )}
                    {folder.pdfCount > 0 && (
                      <>
                        <span className="mx-1.5" aria-hidden="true">
                          ·
                        </span>
                        {folder.pdfCount} PDFs
                      </>
                    )}
                  </p>
                </div>
                <ChevronRight className="h-4 w-4 shrink-0 text-[#94A3B8] transition-transform group-hover:translate-x-0.5 group-hover:text-[#1D4ED8]" />
              </button>
            ))}
          </div>
        </section>
      )}

      {/* Lessons */}
      {data && lessons.length > 0 && (
        <section className="space-y-3">
          <h2 className="text-xs font-semibold tracking-wide text-[#66758C]">Lessons</h2>
          <div className="divide-y divide-slate-200 overflow-hidden rounded-xl border border-slate-200 bg-white">
            {lessons.map((lesson) => {
              const video = typeFilter === 'pdf' ? undefined : lesson.video;
              const pdf = typeFilter === 'video' ? undefined : lesson.pdf;

              return (
                <div
                  key={lesson.key}
                  className="flex flex-col gap-3 p-4 sm:flex-row sm:items-center sm:justify-between hover:bg-slate-50/70 transition-colors"
                >
                  <div className="min-w-0 flex-1 space-y-1">
                    <p className="text-[14px] font-semibold text-[#131C2B] leading-snug">
                      {lesson.title}
                    </p>
                    <p className="text-xs text-[#66758C] tabular-nums">
                      {video && pdf
                        ? `Video (${video.format.toUpperCase()}) · PDF notes`
                        : video
                          ? `Video lecture · ${video.format.toUpperCase()}`
                          : 'PDF study notes'}
                      {lesson.lectureNo !== 999 && (
                        <>
                          <span className="mx-1.5" aria-hidden="true">
                            ·
                          </span>
                          Lecture {lesson.lectureNo}
                        </>
                      )}
                    </p>
                  </div>

                  <div className="flex flex-wrap items-center gap-2 shrink-0">
                    {video && (() => {
                      const tok = tokenForUrl(video.url, tokens);
                      const saved = savedByItem.get(video.id);
                      return (
                        <div className="inline-flex items-center gap-1.5">
                          <button
                            type="button"
                            onClick={() => onPlayVideo(video, tok, saved)}
                            className="jrs-btn-primary inline-flex items-center gap-1.5 rounded-lg bg-[#1D4ED8] px-3.5 py-1.5 text-xs font-semibold text-white hover:bg-[#1E40AF] whitespace-nowrap shrink-0 focus:outline-none focus-visible:ring-2 focus-visible:ring-[#1D4ED8]"
                          >
                            <Play className="h-3.5 w-3.5 fill-current" />
                            Watch
                          </button>
                          {renderDownloadButton(video, tok)}
                        </div>
                      );
                    })()}

                    {pdf && (() => {
                      const tok = tokenForUrl(pdf.url, tokens);
                      const saved = savedByItem.get(pdf.id);
                      return (
                        <div className="inline-flex items-center gap-1.5">
                          <button
                            type="button"
                            onClick={() => onOpenPdf(pdf, tok, saved)}
                            className="jrs-btn-primary inline-flex items-center gap-1.5 rounded-lg bg-[#6D28D9] px-3.5 py-1.5 text-xs font-semibold text-white hover:bg-[#5B21B6] whitespace-nowrap shrink-0 focus:outline-none focus-visible:ring-2 focus-visible:ring-[#6D28D9]"
                          >
                            <FileText className="h-3.5 w-3.5" />
                            View PDF
                          </button>
                          {renderDownloadButton(pdf, tok)}
                        </div>
                      );
                    })()}
                  </div>
                </div>
              );
            })}
          </div>
        </section>
      )}

      {/* Empty Folder */}
      {data && childFolders.length === 0 && lessons.length === 0 && (
        <div className="jrs-card rounded-xl p-10 text-center space-y-1">
          <p className="font-medium text-[#131C2B]">
            {searchQuery.trim() ? 'No matching folders or lessons' : 'This folder is empty'}
          </p>
          <p className="text-sm text-[#66758C]">
            {searchQuery.trim()
              ? 'Try clearing your filter to see everything here.'
              : 'Navigate back to browse other subjects and units.'}
          </p>
        </div>
      )}
    </div>
  );
}
