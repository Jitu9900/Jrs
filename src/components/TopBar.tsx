import React from 'react';
import { RefreshCw } from 'lucide-react';
import type { AppView } from '../types';
import { JrsLogo } from './JrsLogo';

interface TopBarProps {
  view: AppView;
  activeDownloadCount: number;
  hasHistory: boolean;
  isSyncing: boolean;
  onNavigateHome: () => void;
  onNavigateDownloads: () => void;
  onOpenLatestHistory: () => void;
  onRefresh: () => void;
}

export function TopBar({
  view,
  activeDownloadCount,
  hasHistory,
  isSyncing,
  onNavigateHome,
  onNavigateDownloads,
  onOpenLatestHistory,
  onRefresh,
}: TopBarProps) {
  const isHome = view.name === 'home' || view.name === 'course';
  const isDownloads = view.name === 'downloads';

  return (
    <header className="sticky top-0 z-30 border-b border-slate-200/90 bg-white/95 backdrop-blur-sm">
      <div className="mx-auto flex h-16 max-w-6xl items-center justify-between gap-8 px-4 sm:px-6 lg:px-8">
        {/* Zone 1: Brand wordmark */}
        <button
          type="button"
          onClick={onNavigateHome}
          className="flex items-center gap-2.5 whitespace-nowrap shrink-0 text-left focus:outline-none focus-visible:ring-2 focus-visible:ring-[#1D4ED8] focus-visible:ring-offset-2 rounded-lg"
        >
          <JrsLogo size={32} />
          <span className="font-display text-lg font-semibold tracking-tight text-[#131C2B]">
            JRS Mantra
          </span>
        </button>

        {/* Zone 2: Concise single-line navigation links */}
        <nav
          aria-label="Primary navigation"
          className="hidden sm:flex items-center gap-6 text-sm font-medium"
        >
          <button
            type="button"
            onClick={onNavigateHome}
            className={`relative py-1 whitespace-nowrap shrink-0 transition-colors focus:outline-none focus-visible:ring-2 focus-visible:ring-[#1D4ED8] rounded ${
              isHome ? 'text-[#131C2B]' : 'text-[#66758C] hover:text-[#131C2B]'
            }`}
          >
            Courses
            {isHome && (
              <span className="absolute inset-x-0 -bottom-[21px] h-0.5 bg-[#1D4ED8]" />
            )}
          </button>

          <button
            type="button"
            onClick={onNavigateDownloads}
            className={`relative py-1 whitespace-nowrap shrink-0 transition-colors focus:outline-none focus-visible:ring-2 focus-visible:ring-[#1D4ED8] rounded ${
              isDownloads ? 'text-[#131C2B]' : 'text-[#66758C] hover:text-[#131C2B]'
            }`}
          >
            Downloads
            {activeDownloadCount > 0 ? (
              <span className="ml-1.5 font-mono text-xs tabular-nums text-[#1D4ED8]">
                ({activeDownloadCount})
              </span>
            ) : null}
            {isDownloads && (
              <span className="absolute inset-x-0 -bottom-[21px] h-0.5 bg-[#1D4ED8]" />
            )}
          </button>

          {hasHistory && (
            <button
              type="button"
              onClick={onOpenLatestHistory}
              className="py-1 whitespace-nowrap shrink-0 text-[#66758C] hover:text-[#131C2B] transition-colors focus:outline-none focus-visible:ring-2 focus-visible:ring-[#1D4ED8] rounded"
            >
              Resume
            </button>
          )}
        </nav>

        {/* Zone 3: Single primary action */}
        <div className="flex items-center shrink-0">
          <button
            type="button"
            onClick={onRefresh}
            disabled={isSyncing}
            className="jrs-btn-primary inline-flex items-center gap-2 rounded-lg bg-[#1D4ED8] px-4 py-2 text-xs font-semibold text-white hover:bg-[#1E40AF] disabled:opacity-70 whitespace-nowrap shrink-0 focus:outline-none focus-visible:ring-2 focus-visible:ring-[#1D4ED8] focus-visible:ring-offset-2"
          >
            <RefreshCw className={`h-3.5 w-3.5 ${isSyncing ? 'animate-spin' : ''}`} />
            {isSyncing ? 'Syncing' : 'Sync Library'}
          </button>
        </div>
      </div>
    </header>
  );
}
