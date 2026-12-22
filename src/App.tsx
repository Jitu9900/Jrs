import React, { useCallback, useEffect, useRef, useState } from 'react';
import { BookOpen, Download } from 'lucide-react';
import type {
  ActivePdfSession,
  ActiveVideoSession,
  AppView,
  CourseCacheEntry,
  CourseRepoFile,
  DownloadTask,
  MediaItem,
  PdfProgress,
  SavedDownload,
  VideoProgress,
} from './types';
import {
  fetchCatalog,
  fetchCourseMetadata,
  getAllPdfProgress,
  getAllVideoProgress,
  getCachedCatalog,
  getCachedCourse,
  getWifiOnlyPref,
  preloadCoursesInBackground,
  setWifiOnlyPref,
} from './lib/cacheStore';
import { downloadManager } from './lib/downloadManager';
import { detectFormat } from './lib/courseParser';
import { SplashScreen } from './components/SplashScreen';
import { TopBar } from './components/TopBar';
import { HomeView } from './components/HomeView';
import { CourseDetailView } from './components/CourseDetailView';
import { DownloadsView } from './components/DownloadsView';
import { VideoPlayerModal } from './components/VideoPlayerModal';
import { PdfViewerModal } from './components/PdfViewerModal';

export function App() {
  const [showSplash, setShowSplash] = useState(true);
  const [view, setView] = useState<AppView>({ name: 'home' });

  const [courses, setCourses] = useState<CourseRepoFile[]>(
    () => getCachedCatalog()?.courses || [],
  );
  const [courseMetaMap, setCourseMetaMap] = useState<Record<string, CourseCacheEntry>>({});
  const [preloadProgress, setPreloadProgress] = useState({ loaded: 0, total: 0 });
  const [catalogLoading, setCatalogLoading] = useState(false);
  const [catalogError, setCatalogError] = useState<string | null>(null);

  const [courseLoading, setCourseLoading] = useState(false);
  const [courseError, setCourseError] = useState<string | null>(null);

  const [tasks, setTasks] = useState<DownloadTask[]>([]);
  const [savedList, setSavedList] = useState<SavedDownload[]>([]);
  const [wifiOnly, setWifiOnly] = useState<boolean>(() => getWifiOnlyPref());

  const [recentVideos, setRecentVideos] = useState<VideoProgress[]>(() =>
    getAllVideoProgress(),
  );
  const [recentPdfs, setRecentPdfs] = useState<PdfProgress[]>(() =>
    getAllPdfProgress(),
  );

  const [activeVideo, setActiveVideo] = useState<ActiveVideoSession | null>(null);
  const [activePdf, setActivePdf] = useState<ActivePdfSession | null>(null);
  const [toast, setToast] = useState<string | null>(null);

  const preloadAbortRef = useRef<AbortController | null>(null);
  const toastTimerRef = useRef<number | null>(null);

  const showToast = useCallback((message: string) => {
    setToast(message);
    if (toastTimerRef.current) window.clearTimeout(toastTimerRef.current);
    toastTimerRef.current = window.setTimeout(() => setToast(null), 2800);
  }, []);

  const refreshHistory = useCallback(() => {
    setRecentVideos(getAllVideoProgress());
    setRecentPdfs(getAllPdfProgress());
  }, []);

  const startBackgroundPreload = useCallback((list: CourseRepoFile[]) => {
    preloadAbortRef.current?.abort();
    const controller = new AbortController();
    preloadAbortRef.current = controller;

    preloadCoursesInBackground(list, {
      signal: controller.signal,
      concurrency: 2,
      onCourseLoaded: (url, entry) => {
        setCourseMetaMap((prev) => {
          if (prev[url]?.fetchedAt === entry.fetchedAt) return prev;
          return { ...prev, [url]: entry };
        });
      },
      onProgress: (loaded, total) => {
        setPreloadProgress({ loaded, total });
      },
    });
  }, []);

  const loadCatalog = useCallback(
    async (force = false) => {
      setCatalogLoading(true);
      setCatalogError(null);
      try {
        const list = await fetchCatalog(force);
        setCourses(list);
        startBackgroundPreload(list);
      } catch (err) {
        setCatalogError(err instanceof Error ? err.message : 'Unable to load courses');
      } finally {
        setCatalogLoading(false);
      }
    },
    [startBackgroundPreload],
  );

  // Initialize downloads & kick off stale-while-revalidate catalogue + background preload
  useEffect(() => {
    void downloadManager.init();
    const unsubscribe = downloadManager.subscribe((nextTasks, nextSaved) => {
      setTasks(nextTasks);
      setSavedList(nextSaved);
    });

    const cached = getCachedCatalog();
    if (cached && cached.courses.length > 0) {
      setCourses(cached.courses);
      startBackgroundPreload(cached.courses);
    }
    void loadCatalog(false);

    return () => {
      unsubscribe();
      preloadAbortRef.current?.abort();
    };
  }, [loadCatalog, startBackgroundPreload]);

  const loadSingleCourse = useCallback(async (course: CourseRepoFile, force = false) => {
    const cached = getCachedCourse(course.downloadUrl);
    if (cached && !force) {
      setCourseMetaMap((prev) => ({ ...prev, [course.downloadUrl]: cached }));
      setCourseError(null);
      setCourseLoading(false);
      return;
    }

    setCourseLoading(true);
    setCourseError(null);
    try {
      const entry = await fetchCourseMetadata(course, force);
      setCourseMetaMap((prev) => ({ ...prev, [course.downloadUrl]: entry }));
    } catch (err) {
      setCourseError(err instanceof Error ? err.message : 'Unable to load course');
    } finally {
      setCourseLoading(false);
    }
  }, []);

  const handleSelectCourse = useCallback(
    (course: CourseRepoFile) => {
      setView({ name: 'course', course });
      void loadSingleCourse(course, false);
      window.scrollTo({ top: 0, behavior: 'instant' });
    },
    [loadSingleCourse],
  );

  const handlePlayVideo = useCallback(
    (item: MediaItem, token: string, saved?: SavedDownload) => {
      setActiveVideo({
        id: item.id,
        title: item.title,
        course: item.course,
        url: item.url,
        token,
        isOffline: Boolean(saved),
        savedId: saved?.id,
        format: item.format === 'pdf' ? 'mp4' : item.format,
      });
    },
    [],
  );

  const handleOpenPdf = useCallback(
    (item: MediaItem, token: string, saved?: SavedDownload) => {
      setActivePdf({
        id: item.id,
        title: item.title,
        course: item.course,
        url: item.url,
        token,
        isOffline: Boolean(saved),
        savedId: saved?.id,
      });
    },
    [],
  );

  const handleDownloadItem = useCallback(
    (item: MediaItem, token: string) => {
      const task = downloadManager.enqueue({
        itemId: item.id,
        title: item.title,
        course: item.course,
        url: item.url,
        token,
        fileName: item.fileName,
        isPdf: item.isPdf,
        format: item.format,
      });
      if (task.format === 'dash') {
        showToast('DASH offline save is unavailable in browser preview');
      } else {
        showToast(`Queued "${item.title}" for download`);
      }
    },
    [showToast],
  );

  const handleResumeVideo = useCallback((entry: VideoProgress) => {
    const fmt = detectFormat(entry.url);
    setActiveVideo({
      id: entry.itemId,
      title: entry.title,
      course: entry.course,
      url: entry.url,
      token: entry.token,
      isOffline: entry.isOffline,
      savedId: entry.savedId,
      format: fmt === 'hls' || fmt === 'dash' ? fmt : 'mp4',
    });
  }, []);

  const handleResumePdf = useCallback((entry: PdfProgress) => {
    setActivePdf({
      id: entry.itemId,
      title: entry.title,
      course: entry.course,
      url: entry.url,
      token: entry.token,
      isOffline: entry.isOffline,
      savedId: entry.savedId,
    });
  }, []);

  const handleOpenLatestHistory = useCallback(() => {
    const latestVideo = recentVideos[0];
    const latestPdf = recentPdfs[0];
    if (latestVideo && (!latestPdf || latestVideo.updatedAt >= latestPdf.updatedAt)) {
      handleResumeVideo(latestVideo);
    } else if (latestPdf) {
      handleResumePdf(latestPdf);
    }
  }, [recentVideos, recentPdfs, handleResumeVideo, handleResumePdf]);

  const activeDownloadCount = tasks.filter(
    (t) => t.status === 'downloading' || t.status === 'queued',
  ).length;

  const hasHistory = recentVideos.length > 0 || recentPdfs.length > 0;

  return (
    <div className="min-h-screen flex flex-col bg-[#F6F8FB] text-[#131C2B]">
      {showSplash && <SplashScreen onDone={() => setShowSplash(false)} />}

      <TopBar
        view={view}
        activeDownloadCount={activeDownloadCount}
        hasHistory={hasHistory}
        isSyncing={catalogLoading || courseLoading}
        onNavigateHome={() => {
          setView({ name: 'home' });
          window.scrollTo({ top: 0, behavior: 'instant' });
        }}
        onNavigateDownloads={() => {
          setView({ name: 'downloads' });
          window.scrollTo({ top: 0, behavior: 'instant' });
        }}
        onOpenLatestHistory={handleOpenLatestHistory}
        onRefresh={() => {
          if (view.name === 'course') {
            void loadSingleCourse(view.course, true);
          } else {
            void loadCatalog(true);
          }
        }}
      />

      <main className="flex-1 pb-20 sm:pb-12">
        {view.name === 'home' && (
          <HomeView
            courses={courses}
            courseMetaMap={courseMetaMap}
            preloadProgress={preloadProgress}
            loading={catalogLoading}
            error={catalogError}
            recentVideos={recentVideos}
            recentPdfs={recentPdfs}
            savedCount={savedList.length}
            onSelectCourse={handleSelectCourse}
            onRetry={() => void loadCatalog(true)}
            onResumeVideo={handleResumeVideo}
            onResumePdf={handleResumePdf}
            onOpenDownloads={() => setView({ name: 'downloads' })}
          />
        )}

        {view.name === 'course' && (
          <CourseDetailView
            course={view.course}
            data={courseMetaMap[view.course.downloadUrl] || null}
            loading={courseLoading}
            error={courseError}
            savedList={savedList}
            tasks={tasks}
            initialPath={view.initialPath}
            onBackHome={() => setView({ name: 'home' })}
            onRefresh={() => void loadSingleCourse(view.course, true)}
            onPlayVideo={handlePlayVideo}
            onOpenPdf={handleOpenPdf}
            onDownloadItem={handleDownloadItem}
          />
        )}

        {view.name === 'downloads' && (
          <DownloadsView
            tasks={tasks}
            saved={savedList}
            wifiOnly={wifiOnly}
            onToggleWifiOnly={(next) => {
              setWifiOnly(next);
              setWifiOnlyPref(next);
            }}
            onPauseTask={(id) => downloadManager.pause(id)}
            onResumeTask={(id) => downloadManager.resume(id)}
            onCancelTask={(id) => downloadManager.cancel(id)}
            onRemoveTask={(id) => downloadManager.removeTask(id)}
            onClearFinished={() => downloadManager.clearFinishedTasks()}
            onOpenSavedVideo={(item) => {
              setActiveVideo({
                id: item.itemId,
                title: item.title,
                course: item.course,
                url: item.sourceUrl,
                token: '',
                isOffline: true,
                savedId: item.id,
                format: 'mp4',
              });
            }}
            onOpenSavedPdf={(item) => {
              setActivePdf({
                id: item.itemId,
                title: item.title,
                course: item.course,
                url: item.sourceUrl,
                token: '',
                isOffline: true,
                savedId: item.id,
              });
            }}
            onDeleteSaved={(id) => {
              void downloadManager.deleteSaved(id).then(() => {
                showToast('Removed offline copy');
              });
            }}
            onBrowseCourses={() => setView({ name: 'home' })}
          />
        )}
      </main>

      {/* Compact Mobile Bottom Navigation (stays well under 15% mobile height) */}
      <nav
        aria-label="Mobile navigation"
        className="fixed inset-x-0 bottom-0 z-30 flex h-14 items-center justify-around border-t border-slate-200 bg-white/95 backdrop-blur-sm sm:hidden"
      >
        <button
          type="button"
          onClick={() => setView({ name: 'home' })}
          className={`flex flex-1 flex-col items-center justify-center gap-0.5 text-[11px] font-medium ${
            view.name !== 'downloads' ? 'text-[#1D4ED8]' : 'text-[#66758C]'
          }`}
        >
          <BookOpen className="h-4 w-4" />
          Courses
        </button>
        <button
          type="button"
          onClick={() => setView({ name: 'downloads' })}
          className={`flex flex-1 flex-col items-center justify-center gap-0.5 text-[11px] font-medium ${
            view.name === 'downloads' ? 'text-[#1D4ED8]' : 'text-[#66758C]'
          }`}
        >
          <Download className="h-4 w-4" />
          <span>
            Downloads{activeDownloadCount > 0 ? ` (${activeDownloadCount})` : ''}
          </span>
        </button>
      </nav>

      {/* Footer */}
      <footer className="hidden sm:block border-t border-slate-200 bg-white py-5">
        <div className="mx-auto flex max-w-6xl items-center justify-between px-6 lg:px-8 text-xs text-[#66758C]">
          <span>JRS Mantra</span>
          <span>Course library · Video playback · Offline study</span>
        </div>
      </footer>

      {/* Video Player Overlay */}
      {activeVideo && (
        <VideoPlayerModal
          session={activeVideo}
          onClose={() => {
            setActiveVideo(null);
            refreshHistory();
          }}
        />
      )}

      {/* PDF Viewer Overlay */}
      {activePdf && (
        <PdfViewerModal
          session={activePdf}
          onClose={() => {
            setActivePdf(null);
            refreshHistory();
          }}
          onDownload={
            !activePdf.isOffline
              ? () => {
                  downloadManager.enqueue({
                    itemId: activePdf.id,
                    title: activePdf.title,
                    course: activePdf.course,
                    url: activePdf.url,
                    token: activePdf.token,
                    fileName: `${activePdf.title.replace(/[\\/:*?"<>|]+/g, '_')}.pdf`,
                    isPdf: true,
                    format: 'pdf',
                  });
                  showToast(`Queued "${activePdf.title}" PDF`);
                }
              : undefined
          }
        />
      )}

      {/* Subtle Toast */}
      {toast && (
        <div
          role="status"
          aria-live="polite"
          className="fixed bottom-18 sm:bottom-6 left-1/2 z-40 -translate-x-1/2 rounded-lg bg-[#131C2B] px-4 py-2.5 text-xs font-medium text-white shadow-lg animate-jrs-fade-up whitespace-nowrap"
        >
          {toast}
        </div>
      )}
    </div>
  );
}

export default App;
