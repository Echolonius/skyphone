import * as React from "react";
import { toast } from "sonner";
import { Composer } from "@/components/composer";
import { NoticeBanner } from "@/components/notice-banner";
import { OnboardingFlow } from "@/components/onboarding/onboarding-flow";
import { OnboardingPanel } from "@/components/onboarding-panel";
import { PhoneStage } from "@/components/phone-stage";
import { SessionPanel } from "@/components/session-panel";
import { SettingsDialog } from "@/components/settings-dialog";
import { Toolbar } from "@/components/toolbar";
import { Skeleton } from "@/components/ui/skeleton";
import { Toaster } from "@/components/ui/sonner";
import { TooltipProvider } from "@/components/ui/tooltip";
import { createBridge } from "@/lib/bridge";
import { localizeError, translate } from "@/lib/i18n";
import { PreviewRenderer } from "@/lib/preview-renderer";
import type { DesktopState, NoticeView, Preferences } from "@/lib/types";
import { cn } from "@/lib/utils";

function resolveDark(theme: string): boolean {
  if (theme === "dark") return true;
  if (theme === "light") return false;
  return window.matchMedia?.("(prefers-color-scheme: dark)").matches ?? false;
}

export function App() {
  const bridge = React.useMemo(() => createBridge(), []);
  const params = React.useMemo(() => new URLSearchParams(window.location.search), []);
  const [state, setState] = React.useState<DesktopState | null>(null);
  const [fatalError, setFatalError] = React.useState<string | null>(null);
  const [settingsOpen, setSettingsOpen] = React.useState(params.get("panel") === "settings");
  const [langMenuOpen, setLangMenuOpen] = React.useState(params.get("langmenu") === "open");
  const [guideSession, setGuideSession] = React.useState(0);
  const [guideDismissed, setGuideDismissed] = React.useState(false);
  const [guideInitialStep, setGuideInitialStep] = React.useState<number | undefined>(() => {
    const raw = params.get("guide");
    return raw === "1" || raw === "2" || raw === "3" ? Number(raw) - 1 : undefined;
  });
  const introFreeze = React.useMemo(() => {
    const raw = params.get("introFreeze");
    if (raw === null) return null;
    const value = Number(raw);
    return Number.isFinite(value) ? Math.max(0, Math.min(1, value)) : null;
  }, [params]);
  const [dismissedNoticeKey, setDismissedNoticeKey] = React.useState<string | null>(null);
  const [retryingControl, setRetryingControl] = React.useState(false);
  const [systemDark, setSystemDark] = React.useState(() => resolveDark("system"));
  const [frameInfo, setFrameInfo] = React.useState({ hasFrames: false, width: 480, height: 1056 });
  const [tapPulse, setTapPulse] = React.useState(0);
  const canvasRef = React.useRef<HTMLCanvasElement>(null);
  const rendererRef = React.useRef<PreviewRenderer | null>(null);
  const attachCanvas = React.useCallback((el: HTMLCanvasElement | null) => {
    canvasRef.current = el;
    rendererRef.current?.attach(el);
  }, []);
  const inputRef = React.useRef<HTMLTextAreaElement>(null);
  const stateRef = React.useRef<DesktopState | null>(null);
  const prevPhaseRef = React.useRef<string | null>(null);
  const prevActionIdRef = React.useRef<string | null>(null);

  const isMac = React.useMemo(
    () => /Mac|iPhone|iPad/.test(navigator.platform || navigator.userAgent),
    [],
  );

  React.useEffect(() => {
    const mq = window.matchMedia?.("(prefers-color-scheme: dark)");
    if (!mq) return;
    const handler = (e: MediaQueryListEvent) => setSystemDark(e.matches);
    mq.addEventListener("change", handler);
    return () => mq.removeEventListener("change", handler);
  }, []);

  React.useEffect(() => {
    const renderer = new PreviewRenderer((info) => setFrameInfo(info));
    rendererRef.current = renderer;
    renderer.attach(canvasRef.current);
    return () => renderer.destroy();
  }, []);

  const applyState = React.useCallback((next: DesktopState) => {
    const prev = stateRef.current;
    stateRef.current = next;
    setState(next);

    rendererRef.current?.syncDevice(
      next.snapshot.active_device?.id ?? null,
      next.view.has_active_device,
    );

    if (
      prevPhaseRef.current &&
      prevPhaseRef.current !== "error" &&
      next.view.phase === "error" &&
      next.snapshot.error
    ) {
      toast.error(localizeError(next.snapshot.error, next.i18n));
    }
    prevPhaseRef.current = next.view.phase;

    const newestAction = next.view.session.timeline.find(
      (item) =>
        item.item_kind === "action" &&
        ["click", "tap_text", "long_press"].includes(item.action_kind ?? ""),
    );
    if (newestAction && newestAction.id !== prevActionIdRef.current) {
      prevActionIdRef.current = newestAction.id;
      if (prev) setTapPulse((n) => n + 1);
    }
  }, []);

  React.useEffect(() => {
    let disposed = false;
    let unlisten: (() => void) | undefined;
    (async () => {
      try {
        unlisten = await bridge.onState((next) => {
          if (!disposed) applyState(next);
        });
        const initial = await bridge.getState();
        if (disposed) return;
        applyState(initial);
        await bridge.subscribeFrames((bytes) => rendererRef.current?.push(bytes));
      } catch (err) {
        console.error(err);
        if (!disposed) setFatalError(String(err));
      }
    })();
    return () => {
      disposed = true;
      unlisten?.();
    };
  }, [bridge, applyState]);

  const themePref = state?.view.settings.theme ?? params.get("theme") ?? "light";
  const isDark = themePref === "system" ? systemDark : themePref === "dark";
  const showGuide = Boolean(
    state &&
      !guideDismissed &&
      (!state.snapshot.preferences.onboarding_completed ||
        guideSession > 0 ||
        params.get("guide") !== null ||
        introFreeze !== null),
  );

  React.useEffect(() => {
    const root = document.documentElement;
    root.dataset.theme = isDark ? "dark" : "light";
    root.classList.toggle("dark", isDark);
    root.classList.toggle("light", !isDark);
    document.body.classList.toggle("is-macos", isMac);
  }, [isDark, isMac]);

  React.useEffect(() => {
    if (state?.i18n.bcp47) {
      document.documentElement.lang = state.i18n.bcp47;
    }
  }, [state?.i18n.bcp47]);

  const runCommand = React.useCallback(
    async <T,>(command: string, args: Record<string, unknown> = {}): Promise<T | undefined> => {
      try {
        return await bridge.invoke<T>(command, args);
      } catch (err) {
        const bundle = stateRef.current?.i18n;
        toast.error(bundle ? localizeError(err, bundle) : String(err));
        return undefined;
      }
    },
    [bridge],
  );

  const handleSetLocale = React.useCallback(
    async (locale: string | null) => {
      const next = await runCommand<DesktopState>("set_locale", { locale });
      if (next) applyState(next);
    },
    [runCommand, applyState],
  );

  const handleSetTheme = React.useCallback(
    async (theme: string) => {
      const next = await runCommand<DesktopState>("set_theme", { theme });
      if (next) applyState(next);
    },
    [runCommand, applyState],
  );

  const handleUpdatePreferences = React.useCallback(
    async (patch: Partial<Preferences>) => {
      const current = stateRef.current?.snapshot.preferences;
      if (!current) return;
      const prefs = { ...current, ...patch };
      const next = await runCommand<DesktopState>("update_preferences", { prefs });
      if (next) applyState(next);
    },
    [runCommand, applyState],
  );

  const handleRefreshDevices = React.useCallback(async () => {
    await runCommand("refresh_devices");
  }, [runCommand]);

  const handleRetrySession = React.useCallback(async () => {
    setDismissedNoticeKey(null);
    const current = stateRef.current;
    if (current?.view.is_preview_only) setRetryingControl(true);
    try {
      await runCommand("connect_device", {
        deviceId: current?.snapshot.active_device?.id ?? current?.snapshot.selected_device ?? null,
      });
    } finally {
      setRetryingControl(false);
    }
  }, [runCommand]);

  const handleNoticeAction = React.useCallback(
    (command: NonNullable<NoticeView["action_command"]>) => {
      if (command === "start_oauth") void runCommand("start_oauth");
      else if (command === "logout") void runCommand("logout");
      else if (command === "refresh_devices") void handleRefreshDevices();
      else if (command === "retry_session") void handleRetrySession();
    },
    [runCommand, handleRefreshDevices, handleRetrySession],
  );

  const handleCompleteGuide = React.useCallback(async () => {
    setGuideDismissed(true);
    setGuideInitialStep(undefined);
    const next = await runCommand<DesktopState>("set_onboarding_completed", { completed: true });
    if (next) applyState(next);
  }, [runCommand, applyState]);

  const handleReplayGuide = React.useCallback(() => {
    setSettingsOpen(false);
    setGuideInitialStep(undefined);
    setGuideDismissed(false);
    setGuideSession((n) => n + 1);
  }, []);

  React.useEffect(() => {
    if (showGuide) return;
    const onKeyDown = (e: KeyboardEvent) => {
      const mod = e.metaKey || e.ctrlKey;
      if (mod && e.key === ",") {
        e.preventDefault();
        setSettingsOpen((open) => !open);
      } else if (mod && e.key === "/") {
        e.preventDefault();
        if (stateRef.current?.view.composer.can_type) inputRef.current?.focus();
      } else if (e.key === "Escape" && !settingsOpen) {
        if (stateRef.current?.view.is_session) {
          void runCommand("disconnect_device");
        }
      }
    };
    document.addEventListener("keydown", onKeyDown);
    return () => document.removeEventListener("keydown", onKeyDown);
  }, [runCommand, settingsOpen, showGuide]);

  if (!state) {
    return (
      <div className="flex h-full flex-col bg-background">
        <div className="h-12 border-b border-border" />
        <div className="grid flex-1 grid-cols-[minmax(0,1fr)_340px] gap-4 p-4">
          <div className="flex items-center justify-center rounded-2xl border border-border bg-secondary/40">
            <Skeleton className="h-[440px] w-[212px] rounded-[36px]" />
          </div>
          <div className="space-y-3 rounded-2xl border border-border p-4">
            <Skeleton className="h-6 w-40" />
            <Skeleton className="h-24 w-full" />
            <Skeleton className="h-24 w-full" />
            <Skeleton className="h-20 w-full" />
          </div>
        </div>
        {fatalError && (
          <div className="px-6 pb-4 text-center text-[12px] text-danger">{fatalError}</div>
        )}
      </div>
    );
  }

  return (
    <TooltipProvider delayDuration={350}>
      <div
        className={cn(
          "flex h-full flex-col bg-background text-foreground transition-colors duration-200",
          isMac && "rounded-xl",
        )}
      >
        <Toolbar
          state={state}
          isMac={isMac}
          settingsOpen={settingsOpen}
          langMenuOpen={langMenuOpen}
          onLangMenuOpenChange={setLangMenuOpen}
          onOpenSettings={() => setSettingsOpen(true)}
          onSelectDevice={(id) => void runCommand("select_device", { deviceId: id })}
          onRefreshDevices={() => void handleRefreshDevices()}
          onMuteVoice={() => void runCommand("set_voice", { enabled: false })}
          onSetLocale={(loc) => void handleSetLocale(loc)}
          onSetTheme={(theme) => void handleSetTheme(theme)}
        />

        <NoticeBanner
          state={state}
          dismissedKey={dismissedNoticeKey}
          onDismiss={setDismissedNoticeKey}
          onAction={handleNoticeAction}
        />

        <main
          id="workspace"
          className="grid min-h-0 flex-1 grid-cols-[minmax(0,1fr)_352px] gap-3.5 px-4 pb-1.5 pt-3 max-[1040px]:grid-cols-[minmax(0,1fr)_316px] max-[1040px]:gap-3 max-[1040px]:px-3"
        >
          <PhoneStage
            state={state}
            bridge={bridge}
            canvasRef={attachCanvas}
            frameSize={{ width: frameInfo.width, height: frameInfo.height }}
            hasFrames={frameInfo.hasFrames}
            tapPulse={tapPulse}
          />

          <aside className="flex min-h-0 min-w-0 flex-col overflow-hidden rounded-2xl border border-border bg-card shadow-[var(--shadow-card)]">
            {state.view.is_session ? (
              <SessionPanel
                state={state}
                retrying={retryingControl}
                onRetryPreview={() => void handleRetrySession()}
              />
            ) : (
              <OnboardingPanel
                state={state}
                onStartOAuth={() => void runCommand("start_oauth")}
                onCancelOAuth={() => void runCommand("cancel_oauth")}
                onImportCodex={async () => {
                  const res = await runCommand("import_codex");
                  if (res !== undefined) toast.success(translate(state.i18n, "toast.codexImported"));
                }}
                onRefreshDevices={() => void handleRefreshDevices()}
                onSelectDevice={(id) => void runCommand("select_device", { deviceId: id })}
                onConnect={() => void handleRetrySession()}
              />
            )}
          </aside>
        </main>

        <Composer
          state={state}
          isMac={isMac}
          inputRef={inputRef}
          onSend={async (text) => {
            const res = await runCommand("send_instruction", { text });
            if (res !== undefined || bridge.isMock) {
              toast.success(translate(state.i18n, "toast.sent"));
              return true;
            }
            return false;
          }}
          onToggleVoice={() =>
            void runCommand("set_voice", { enabled: !state.snapshot.auth.oauth_waiting && !state.view.composer.voice_active })
          }
          onSetMic={(mic) => void handleUpdatePreferences({ mic })}
          onStop={() => void runCommand("disconnect_device")}
        />

        <SettingsDialog
          state={state}
          open={settingsOpen}
          onOpenChange={setSettingsOpen}
          onUpdatePreferences={(patch) => void handleUpdatePreferences(patch)}
          onSetLocale={(loc) => void handleSetLocale(loc)}
          onLogout={() => {
            setSettingsOpen(false);
            void runCommand("logout");
          }}
          onReplayGuide={handleReplayGuide}
        />

        {showGuide && (
          <OnboardingFlow
            key={guideSession}
            i18n={state.i18n}
            dark={isDark}
            isMac={isMac}
            initialStep={guideInitialStep}
            freezeIntroProgress={introFreeze}
            onComplete={() => void handleCompleteGuide()}
          />
        )}

        <Toaster theme={isDark ? "dark" : "light"} />
      </div>
    </TooltipProvider>
  );
}
