import React, { useMemo, useState } from 'react';
import {
  BookOpen,
  ChevronRight,
  FileText,
  Play,
  Search,
  X,
  AlertCircle,
  RefreshCw,
} from 'lucide-react';
import type {
  CourseCacheEntry,
  CourseRepoFile,
  PdfProgress,
  VideoProgress,
} from '../types';
import {
  displayCourseTitle,
  formatDuration,
  formatRelativeTime,
} from '../lib/courseParser';

interface HomeViewProps {
  courses: CourseRepoFile[];
  courseMetaMap: Record<string, CourseCacheEntry>;
  preloadProgress: { loaded: number; total: number };
  loading: boolean;
  error: string | null;
  recentVideos: VideoProgress[];
  recentPdfs: PdfProgress[];
  savedCount: number;
  onSelectCourse: (course: CourseRepoFile) => void;
  onRetry: () => void;
  onResumeVideo: (entry: VideoProgress) => void;
  onResumePdf: (entry: PdfProgress) => void;
  onOpenDownloads: () => void;
}

export function HomeView({
  courses,
  courseMetaMap,
  preloadProgress,
  loading,
  error,
  recentVideos,
  recentPdfs,
  savedCount,
  onSelectCourse,
  onRetry,
  onResumeVideo,
  onResumePdf,
  onOpenDownloads,
}: HomeViewProps) {
  const [query, setQuery] = useState('');

  const filteredCourses = useMemo(() => {
    const trimmed = query.trim().toLowerCase();
    if (!trimmed) return courses;
    return courses.filter((course) => {
      const title = displayCourseTitle(course.name).toLowerCase();
      if (title.includes(trimmed)) return true;
      const meta = courseMetaMap[course.downloadUrl];
      if (!meta) return false;
      return meta.items.some(
        (item) =>
          item.title.toLowerCase().includes(trimmed) ||
          item.subject.toLowerCase().includes(trimmed),
      );
    });
  }, [courses, courseMetaMap, query]);

  const totals = useMemo(() => {
    let videos = 0;
    let pdfs = 0;
    Object.values(courseMetaMap).forEach((entry) => {
      videos += entry.videoCount;
      pdfs += entry.pdfCount;
    });
    return { videos, pdfs };
  }, [courseMetaMap]);

  const recentItems = useMemo(() => {
    const combined: Array<
      | { kind: 'video'; updatedAt: number; data: VideoProgress }
      | { kind: 'pdf'; updatedAt: number; data: PdfProgress }
    > = [
      ...recentVideos.map((v) => ({ kind: 'video' as const, updatedAt: v.updatedAt, data: v })),
      ...recentPdfs.map((p) => ({ kind: 'pdf' as const, updatedAt: p.updatedAt, data: p })),
    ];
    return combined.sort((a, b) => b.updatedAt - a.updatedAt).slice(0, 3);
  }, [recentVideos, recentPdfs]);

  const preloadDone =
    preloadProgress.total > 0 && preloadProgress.loaded >= preloadProgress.total;

  return (
    <div className="mx-auto max-w-6xl px-4 py-8 sm:px-6 lg:px-8 space-y-10">
      {/* Compact Hero / Library Heading */}
      <section className="flex flex-col gap-6 lg:flex-row lg:items-end lg:justify-between border-b border-slate-200 pb-8">
        <div className="space-y-2.5 max-w-2xl">
          <h1 className="font-display text-3xl sm:text-4xl font-semibold tracking-tight text-[#131C2B] text-balance">
            Your course library
          </h1>
          <p className="text-[15px] leading-relaxed text-[#4B586E]">
            Browse nested subjects, units, video lectures, and PDF notes. Course folders
            load in the background so opening any subject feels immediate.
          </p>
          {courses.length > 0 && (
            <div className="flex flex-wrap items-center gap-x-2.5 gap-y-1 pt-1 text-[13px] text-[#66758C] tabular-nums">
              <span>{courses.length} courses</span>
              <span aria-hidden="true">·</span>
              <span>{totals.videos} videos indexed</span>
              <span aria-hidden="true">·</span>
              <span>{totals.pdfs} PDFs indexed</span>
              {savedCount > 0 && (
                <>
                  <span aria-hidden="true">·</span>
                  <button
                    type="button"
                    onClick={onOpenDownloads}
                    className="text-[#0F766E] font-medium hover:underline focus:outline-none focus-visible:ring-2 focus-visible:ring-[#0F766E] rounded"
                  >
                    {savedCount} saved offline
                  </button>
                </>
              )}
              {!preloadDone && preloadProgress.total > 0 && (
                <>
                  <span aria-hidden="true">·</span>
                  <span className="text-[#1D4ED8]">
                    Preloading folders ({preloadProgress.loaded}/{preloadProgress.total})
                  </span>
                </>
              )}
            </div>
          )}
        </div>

        {/* Search Input */}
        <div className="w-full lg:w-80 shrink-0">
          <label htmlFor="course-search" className="sr-only">
            Search courses or lessons
          </label>
          <div className="relative">
            <Search className="pointer-events-none absolute left-3.5 top-1/2 h-4 w-4 -translate-y-1/2 text-[#66758C]" />
            <input
              id="course-search"
              type="search"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder="Search courses or topics"
              className="w-full rounded-lg border border-slate-300 bg-white py-2.5 pl-10 pr-9 text-sm text-[#131C2B] placeholder:text-[#66758C] focus:border-[#1D4ED8] focus:outline-none focus:ring-2 focus:ring-[#1D4ED8]/15"
            />
            {query && (
              <button
                type="button"
                aria-label="Clear search"
                onClick={() => setQuery('')}
                className="absolute right-2.5 top-1/2 -translate-y-1/2 rounded p-1 text-[#66758C] hover:text-[#131C2B]"
              >
                <X className="h-4 w-4" />
              </button>
            )}
          </div>
        </div>
      </section>

      {/* Continue Learning Strip */}
      {recentItems.length > 0 && !query.trim() && (
        <section className="space-y-4">
          <div className="flex items-baseline justify-between">
            <h2 className="font-display text-lg font-semibold text-[#131C2B]">
              Continue learning
            </h2>
          </div>

          <div className="grid grid-cols-1 gap-4 md:grid-cols-3">
            {recentItems.map((item) => {
              if (item.kind === 'video') {
                const v = item.data;
                const pct =
                  v.durationSec > 0
                    ? Math.min(100, Math.round((v.positionSec / v.durationSec) * 100))
                    : 0;
                return (
                  <button
                    key={`rv_${v.itemId}`}
                    type="button"
                    onClick={() => onResumeVideo(v)}
                    className="jrs-card jrs-card-interactive group flex flex-col justify-between rounded-xl p-4 text-left focus:outline-none focus-visible:ring-2 focus-visible:ring-[#1D4ED8]"
                  >
                    <div className="space-y-2">
                      <div className="flex items-center gap-2 text-xs text-[#1D4ED8] font-medium">
                        <Play className="h-3.5 w-3.5 fill-current" />
                        <span>Video</span>
                        <span className="text-[#94A3B8]" aria-hidden="true">
                          ·
                        </span>
                        <span className="text-[#66758C] font-normal">
                          {formatRelativeTime(v.updatedAt)}
                        </span>
                      </div>
                      <p className="text-sm font-semibold text-[#131C2B] line-clamp-2 group-hover:text-[#1D4ED8] transition-colors">
                        {v.title}
                      </p>
                      <p className="text-xs text-[#66758C] truncate">
                        {displayCourseTitle(v.course)}
                      </p>
                    </div>
                    <div className="mt-4 space-y-1.5">
                      <div className="h-1 w-full overflow-hidden rounded-full bg-slate-100">
                        <div
                          className="h-full rounded-full bg-[#1D4ED8]"
                          style={{ width: `${pct}%` }}
                        />
                      </div>
                      <p className="font-mono text-[11px] text-[#66758C] tabular-nums">
                        {formatDuration(v.positionSec)}
                        {v.durationSec > 0 ? ` / ${formatDuration(v.durationSec)}` : ''}
                      </p>
                    </div>
                  </button>
                );
              }

              const p = item.data;
              const pct =
                p.numPages > 0 ? Math.min(100, Math.round((p.page / p.numPages) * 100)) : 0;
              return (
                <button
                  key={`rp_${p.itemId}`}
                  type="button"
                  onClick={() => onResumePdf(p)}
                  className="jrs-card jrs-card-interactive group flex flex-col justify-between rounded-xl p-4 text-left focus:outline-none focus-visible:ring-2 focus-visible:ring-[#6D28D9]"
                >
                  <div className="space-y-2">
                    <div className="flex items-center gap-2 text-xs text-[#6D28D9] font-medium">
                      <FileText className="h-3.5 w-3.5" />
                      <span>PDF</span>
                      <span className="text-[#94A3B8]" aria-hidden="true">
                        ·
                      </span>
                      <span className="text-[#66758C] font-normal">
                        {formatRelativeTime(p.updatedAt)}
                      </span>
                    </div>
                    <p className="text-sm font-semibold text-[#131C2B] line-clamp-2 group-hover:text-[#6D28D9] transition-colors">
                      {p.title}
                    </p>
                    <p className="text-xs text-[#66758C] truncate">
                      {displayCourseTitle(p.course)}
                    </p>
                  </div>
                  <div className="mt-4 space-y-1.5">
                    <div className="h-1 w-full overflow-hidden rounded-full bg-slate-100">
                      <div
                        className="h-full rounded-full bg-[#6D28D9]"
                        style={{ width: `${pct}%` }}
                      />
                    </div>
                    <p className="font-mono text-[11px] text-[#66758C] tabular-nums">
                      Page {p.page}
                      {p.numPages > 0 ? ` of ${p.numPages}` : ''}
                    </p>
                  </div>
                </button>
              );
            })}
          </div>
        </section>
      )}

      {/* Available Courses Grid */}
      <section className="space-y-4">
        <div className="flex items-baseline justify-between gap-4">
          <h2 className="font-display text-lg font-semibold text-[#131C2B]">
            Available courses
          </h2>
          {query.trim() && (
            <span className="text-xs text-[#66758C] tabular-nums">
              {filteredCourses.length} matching
            </span>
          )}
        </div>

        {/* Loading skeleton */}
        {loading && courses.length === 0 && (
          <div className="grid grid-cols-1 gap-4 md:grid-cols-2 lg:grid-cols-3">
            {[0, 1, 2, 3, 4, 5].map((idx) => (
              <div
                key={idx}
                className="jrs-card rounded-xl p-5 space-y-3 animate-pulse"
              >
                <div className="h-9 w-9 rounded-lg bg-slate-200" />
                <div className="h-4 w-3/4 rounded bg-slate-200" />
                <div className="h-3 w-1/2 rounded bg-slate-100" />
              </div>
            ))}
          </div>
        )}

        {/* Error state */}
        {error && courses.length === 0 && (
          <div className="jrs-card rounded-xl p-8 text-center space-y-4">
            <div className="mx-auto flex h-11 w-11 items-center justify-center rounded-full bg-red-50 text-[#DC2626]">
              <AlertCircle className="h-5 w-5" />
            </div>
            <div className="space-y-1">
              <p className="font-semibold text-[#131C2B]">Unable to load courses</p>
              <p className="text-sm text-[#66758C] max-w-md mx-auto">{error}</p>
            </div>
            <button
              type="button"
              onClick={onRetry}
              className="jrs-btn-primary inline-flex items-center gap-2 rounded-lg bg-[#1D4ED8] px-4 py-2 text-sm font-medium text-white hover:bg-[#1E40AF]"
            >
              <RefreshCw className="h-4 w-4" />
              Try again
            </button>
          </div>
        )}

        {/* Non-blocking error banner when showing cached data */}
        {error && courses.length > 0 && (
          <div className="flex items-center justify-between gap-4 rounded-lg border border-amber-200 bg-amber-50 px-4 py-3 text-sm text-amber-900">
            <span>Showing cached courses. Could not refresh: {error}</span>
            <button
              type="button"
              onClick={onRetry}
              className="font-semibold text-amber-900 underline whitespace-nowrap shrink-0"
            >
              Retry
            </button>
          </div>
        )}

        {/* Empty state */}
        {!loading && !error && filteredCourses.length === 0 && (
          <div className="jrs-card rounded-xl p-10 text-center space-y-2">
            <p className="font-medium text-[#131C2B]">
              {query.trim() ? 'No courses match your search' : 'No courses are available right now'}
            </p>
            <p className="text-sm text-[#66758C]">
              {query.trim()
                ? 'Try a different keyword or clear the search filter.'
                : 'Use Sync Library to check for newly published courses.'}
            </p>
          </div>
        )}

        {/* Course Cards */}
        {filteredCourses.length > 0 && (
          <div className="grid grid-cols-1 gap-4 md:grid-cols-2 lg:grid-cols-3">
            {filteredCourses.map((course, idx) => {
              const title = displayCourseTitle(course.name);
              const meta = courseMetaMap[course.downloadUrl];
              return (
                <button
                  key={course.downloadUrl}
                  type="button"
                  onClick={() => onSelectCourse(course)}
                  style={{ animationDelay: `${Math.min(idx * 30, 240)}ms` }}
                  className="jrs-card jrs-card-interactive animate-jrs-fade-up group flex items-center gap-4 rounded-xl p-5 text-left focus:outline-none focus-visible:ring-2 focus-visible:ring-[#1D4ED8]"
                >
                  <div className="flex h-11 w-11 shrink-0 items-center justify-center rounded-lg bg-[#EFF4FF] text-[#1D4ED8] transition-colors group-hover:bg-[#1D4ED8] group-hover:text-white">
                    <BookOpen className="h-5 w-5" />
                  </div>

                  <div className="min-w-0 flex-1 space-y-1">
                    <h3 className="truncate font-display text-[15px] font-semibold text-[#131C2B] group-hover:text-[#1D4ED8] transition-colors">
                      {title}
                    </h3>
                    {meta ? (
                      <p className="truncate text-xs text-[#66758C] tabular-nums">
                        {meta.folderCount} folders
                        <span className="mx-1.5" aria-hidden="true">
                          ·
                        </span>
                        {meta.videoCount} videos
                        <span className="mx-1.5" aria-hidden="true">
                          ·
                        </span>
                        {meta.pdfCount} PDFs
                      </p>
                    ) : (
                      <p className="truncate text-xs text-[#66758C]">
                        Subjects · Units · Lessons
                      </p>
                    )}
                  </div>

                  <ChevronRight className="h-4 w-4 shrink-0 text-[#94A3B8] transition-transform group-hover:translate-x-0.5 group-hover:text-[#1D4ED8]" />
                </button>
              );
            })}
          </div>
        )}
      </section>
    </div>
  );
}
