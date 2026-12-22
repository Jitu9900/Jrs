import React, { useMemo } from 'react';
import {
  AlertCircle,
  CheckCircle2,
  FileText,
  HardDrive,
  Pause,
  Play,
  RotateCcw,
  Trash2,
  Wifi,
  X,
} from 'lucide-react';
import type { DownloadTask, SavedDownload } from '../types';
import {
  displayCourseTitle,
  formatBytes,
  formatRelativeTime,
} from '../lib/courseParser';

interface DownloadsViewProps {
  tasks: DownloadTask[];
  saved: SavedDownload[];
  wifiOnly: boolean;
  onToggleWifiOnly: (next: boolean) => void;
  onPauseTask: (id: string) => void;
  onResumeTask: (id: string) => void;
  onCancelTask: (id: string) => void;
  onRemoveTask: (id: string) => void;
  onClearFinished: () => void;
  onOpenSavedVideo: (item: SavedDownload) => void;
  onOpenSavedPdf: (item: SavedDownload) => void;
  onDeleteSaved: (id: string) => void;
  onBrowseCourses: () => void;
}

export function DownloadsView({
  tasks,
  saved,
  wifiOnly,
  onToggleWifiOnly,
  onPauseTask,
  onResumeTask,
  onCancelTask,
  onRemoveTask,
  onClearFinished,
  onOpenSavedVideo,
  onOpenSavedPdf,
  onDeleteSaved,
  onBrowseCourses,
}: DownloadsViewProps) {
  const totalSavedBytes = useMemo(
    () => saved.reduce((sum, item) => sum + item.sizeBytes, 0),
    [saved],
  );

  const activeCount = useMemo(
    () =>
      tasks.filter(
        (t) => t.status === 'downloading' || t.status === 'queued' || t.status === 'paused',
      ).length,
    [tasks],
  );

  const finishedCount = tasks.length - activeCount;

  const renderStatusMeta = (task: DownloadTask) => {
    switch (task.status) {
      case 'downloading':
        return {
          label: task.statusDetail || 'Downloading',
          colorClass: 'text-[#1D4ED8]',
          barClass: 'bg-[#1D4ED8]',
        };
      case 'queued':
        return {
          label: 'Waiting in queue',
          colorClass: 'text-[#66758C]',
          barClass: 'bg-slate-400',
        };
      case 'paused':
        return {
          label: task.statusDetail || 'Paused',
          colorClass: 'text-[#B45309]',
          barClass: 'bg-[#D97706]',
        };
      case 'completed':
        return {
          label: 'Saved offline',
          colorClass: 'text-[#0F766E]',
          barClass: 'bg-[#0F766E]',
        };
      case 'failed':
        return {
          label: task.error || 'Failed',
          colorClass: 'text-[#DC2626]',
          barClass: 'bg-[#DC2626]',
        };
      case 'cancelled':
        return {
          label: 'Cancelled',
          colorClass: 'text-[#66758C]',
          barClass: 'bg-slate-300',
        };
    }
  };

  return (
    <div className="mx-auto max-w-6xl px-4 py-8 sm:px-6 lg:px-8 space-y-10">
      {/* Header & Storage Summary */}
      <section className="flex flex-col gap-5 sm:flex-row sm:items-end sm:justify-between border-b border-slate-200 pb-6">
        <div className="space-y-2">
          <h1 className="font-display text-2xl sm:text-3xl font-semibold tracking-tight text-[#131C2B]">
            Offline downloads
          </h1>
          <div className="flex flex-wrap items-center gap-x-2.5 gap-y-1 text-xs text-[#66758C] tabular-nums">
            <span className="inline-flex items-center gap-1.5 text-[#131C2B] font-medium">
              <HardDrive className="h-3.5 w-3.5 text-[#0F766E]" />
              {formatBytes(totalSavedBytes)} used
            </span>
            <span aria-hidden="true">·</span>
            <span>{saved.length} saved files</span>
            <span aria-hidden="true">·</span>
            <span>{activeCount} in queue</span>
          </div>
        </div>

        {/* Optional Wi-Fi-only preference */}
        <label className="inline-flex items-center gap-2.5 self-start sm:self-auto cursor-pointer select-none rounded-lg border border-slate-200 bg-white px-3.5 py-2 text-xs font-medium text-[#131C2B] hover:border-slate-300 transition-colors">
          <Wifi className="h-3.5 w-3.5 text-[#1D4ED8]" />
          <span>Wi-Fi only downloads</span>
          <input
            type="checkbox"
            checked={wifiOnly}
            onChange={(e) => onToggleWifiOnly(e.target.checked)}
            className="h-4 w-4 accent-[#1D4ED8] cursor-pointer"
          />
        </label>
      </section>

      {/* Download Queue */}
      <section className="space-y-3">
        <div className="flex items-center justify-between gap-4">
          <h2 className="font-display text-lg font-semibold text-[#131C2B]">
            Download queue
          </h2>
          {finishedCount > 0 && (
            <button
              type="button"
              onClick={onClearFinished}
              className="text-xs font-medium text-[#66758C] hover:text-[#131C2B] transition-colors whitespace-nowrap"
            >
              Clear finished
            </button>
          )}
        </div>

        {tasks.length === 0 ? (
          <div className="jrs-card rounded-xl p-6 text-sm text-[#66758C]">
            No active or queued downloads. Save any video or PDF from a course folder to study offline.
          </div>
        ) : (
          <div className="divide-y divide-slate-200 overflow-hidden rounded-xl border border-slate-200 bg-white">
            {tasks.map((task) => {
              const meta = renderStatusMeta(task);
              const showBar =
                task.status === 'downloading' ||
                task.status === 'paused' ||
                task.status === 'completed';
              const transferredText =
                task.totalBytes > 0
                  ? `${formatBytes(task.receivedBytes)} / ${formatBytes(task.totalBytes)}`
                  : task.receivedBytes > 0
                    ? formatBytes(task.receivedBytes)
                    : '';

              return (
                <div key={task.id} className="p-4 space-y-2.5">
                  <div className="flex items-start justify-between gap-4">
                    <div className="min-w-0 flex-1 space-y-1">
                      <p className="truncate text-[14px] font-semibold text-[#131C2B]">
                        {task.title}
                      </p>
                      <div className="flex flex-wrap items-center gap-x-2 gap-y-0.5 text-xs tabular-nums">
                        <span className={`inline-flex items-center gap-1 font-medium ${meta.colorClass}`}>
                          {task.status === 'completed' && <CheckCircle2 className="h-3.5 w-3.5" />}
                          {task.status === 'failed' && <AlertCircle className="h-3.5 w-3.5" />}
                          {meta.label}
                        </span>
                        {transferredText && (
                          <>
                            <span className="text-[#94A3B8]" aria-hidden="true">
                              ·
                            </span>
                            <span className="font-mono text-[#66758C]">{transferredText}</span>
                          </>
                        )}
                        {task.status === 'downloading' && task.speedBps > 0 && (
                          <>
                            <span className="text-[#94A3B8]" aria-hidden="true">
                              ·
                            </span>
                            <span className="font-mono text-[#66758C]">
                              {formatBytes(task.speedBps)}/s
                            </span>
                          </>
                        )}
                        <span className="text-[#94A3B8]" aria-hidden="true">
                          ·
                        </span>
                        <span className="text-[#66758C]">{task.format.toUpperCase()}</span>
                      </div>
                    </div>

                    {/* Queue Controls */}
                    <div className="flex items-center gap-1.5 shrink-0">
                      {(task.status === 'downloading' || task.status === 'queued') && (
                        <button
                          type="button"
                          onClick={() => onPauseTask(task.id)}
                          aria-label={`Pause ${task.title}`}
                          className="inline-flex h-8 w-8 items-center justify-center rounded-lg border border-slate-200 text-[#4B586E] hover:border-[#B45309] hover:text-[#B45309] transition-colors"
                        >
                          <Pause className="h-3.5 w-3.5" />
                        </button>
                      )}

                      {(task.status === 'paused' || task.status === 'cancelled') &&
                        task.format !== 'dash' && (
                          <button
                            type="button"
                            onClick={() => onResumeTask(task.id)}
                            aria-label={`Resume ${task.title}`}
                            className="inline-flex h-8 w-8 items-center justify-center rounded-lg border border-slate-200 text-[#1D4ED8] hover:border-[#1D4ED8] transition-colors"
                          >
                            <Play className="h-3.5 w-3.5 fill-current" />
                          </button>
                        )}

                      {task.status === 'failed' && task.format !== 'dash' && (
                        <button
                          type="button"
                          onClick={() => onResumeTask(task.id)}
                          aria-label={`Retry ${task.title}`}
                          className="inline-flex h-8 w-8 items-center justify-center rounded-lg border border-slate-200 text-[#1D4ED8] hover:border-[#1D4ED8] transition-colors"
                        >
                          <RotateCcw className="h-3.5 w-3.5" />
                        </button>
                      )}

                      {task.status === 'downloading' ||
                      task.status === 'queued' ||
                      task.status === 'paused' ? (
                        <button
                          type="button"
                          onClick={() => onCancelTask(task.id)}
                          aria-label={`Cancel ${task.title}`}
                          className="inline-flex h-8 w-8 items-center justify-center rounded-lg border border-slate-200 text-[#66758C] hover:border-[#DC2626] hover:text-[#DC2626] transition-colors"
                        >
                          <X className="h-3.5 w-3.5" />
                        </button>
                      ) : (
                        <button
                          type="button"
                          onClick={() => onRemoveTask(task.id)}
                          aria-label={`Dismiss ${task.title}`}
                          className="inline-flex h-8 w-8 items-center justify-center rounded-lg text-[#94A3B8] hover:text-[#4B586E] transition-colors"
                        >
                          <X className="h-3.5 w-3.5" />
                        </button>
                      )}
                    </div>
                  </div>

                  {showBar && (
                    <div className="flex items-center gap-3">
                      <div className="h-1.5 flex-1 overflow-hidden rounded-full bg-slate-100">
                        <div
                          className={`h-full rounded-full transition-all duration-200 ${meta.barClass}`}
                          style={{ width: `${Math.min(100, Math.max(0, task.progress))}%` }}
                        />
                      </div>
                      <span className="w-10 text-right font-mono text-[11px] text-[#4B586E] tabular-nums">
                        {task.progress}%
                      </span>
                    </div>
                  )}
                </div>
              );
            })}
          </div>
        )}
      </section>

      {/* Saved Offline Library */}
      <section className="space-y-3">
        <h2 className="font-display text-lg font-semibold text-[#131C2B]">
          Saved files
        </h2>

        {saved.length === 0 ? (
          <div className="jrs-card rounded-xl p-10 text-center space-y-3">
            <p className="font-medium text-[#131C2B]">No saved files yet</p>
            <p className="text-sm text-[#66758C]">
              Downloaded videos and PDFs appear here with instant offline playback.
            </p>
            <button
              type="button"
              onClick={onBrowseCourses}
              className="jrs-btn-primary inline-flex items-center gap-2 rounded-lg bg-[#1D4ED8] px-4 py-2 text-xs font-semibold text-white hover:bg-[#1E40AF]"
            >
              Browse courses
            </button>
          </div>
        ) : (
          <div className="divide-y divide-slate-200 overflow-hidden rounded-xl border border-slate-200 bg-white">
            {saved.map((item) => (
              <div
                key={item.id}
                className="flex flex-col gap-3 p-4 sm:flex-row sm:items-center sm:justify-between hover:bg-slate-50/70 transition-colors"
              >
                <div className="flex items-start gap-3.5 min-w-0 flex-1">
                  <div
                    className={`flex h-10 w-10 shrink-0 items-center justify-center rounded-lg ${
                      item.isPdf
                        ? 'bg-violet-50 text-[#6D28D9]'
                        : 'bg-[#EFF4FF] text-[#1D4ED8]'
                    }`}
                  >
                    {item.isPdf ? (
                      <FileText className="h-5 w-5" />
                    ) : (
                      <Play className="h-4 w-4 fill-current" />
                    )}
                  </div>
                  <div className="min-w-0 flex-1 space-y-0.5">
                    <p className="truncate text-[14px] font-semibold text-[#131C2B]">
                      {item.title}
                    </p>
                    <p className="truncate text-xs text-[#66758C] tabular-nums">
                      <span className="font-mono font-medium text-[#4B586E]">
                        {formatBytes(item.sizeBytes)}
                      </span>
                      <span className="mx-1.5" aria-hidden="true">
                        ·
                      </span>
                      <span>{item.isPdf ? 'PDF' : 'Video'}</span>
                      <span className="mx-1.5" aria-hidden="true">
                        ·
                      </span>
                      <span>{displayCourseTitle(item.course)}</span>
                      <span className="mx-1.5" aria-hidden="true">
                        ·
                      </span>
                      <span>{formatRelativeTime(item.savedAt)}</span>
                    </p>
                  </div>
                </div>

                <div className="flex items-center gap-2 shrink-0">
                  <button
                    type="button"
                    onClick={() =>
                      item.isPdf ? onOpenSavedPdf(item) : onOpenSavedVideo(item)
                    }
                    className={`jrs-btn-primary inline-flex items-center gap-1.5 rounded-lg px-3.5 py-1.5 text-xs font-semibold text-white whitespace-nowrap ${
                      item.isPdf
                        ? 'bg-[#6D28D9] hover:bg-[#5B21B6]'
                        : 'bg-[#1D4ED8] hover:bg-[#1E40AF]'
                    }`}
                  >
                    {item.isPdf ? (
                      <>
                        <FileText className="h-3.5 w-3.5" />
                        Open PDF
                      </>
                    ) : (
                      <>
                        <Play className="h-3.5 w-3.5 fill-current" />
                        Play
                      </>
                    )}
                  </button>
                  <button
                    type="button"
                    onClick={() => onDeleteSaved(item.id)}
                    aria-label={`Delete ${item.title}`}
                    className="inline-flex h-8 w-8 items-center justify-center rounded-lg border border-slate-200 text-[#66758C] hover:border-[#DC2626] hover:text-[#DC2626] transition-colors"
                  >
                    <Trash2 className="h-4 w-4" />
                  </button>
                </div>
              </div>
            ))}
          </div>
        )}
      </section>
    </div>
  );
}
