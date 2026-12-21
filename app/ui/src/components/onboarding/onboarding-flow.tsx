import * as React from "react";
import { AnimatePresence, motion, useReducedMotion } from "motion/react";
import {
  ArrowRight,
  ArrowUp,
  Camera,
  Check,
  ChevronLeft,
  Image as ImageIcon,
  Loader2,
  MessageSquare,
  Mic,
  Play,
  RefreshCw,
  Settings2,
  Sparkles,
  Square,
  Usb,
  Wifi,
} from "lucide-react";
import { AnimatedTabs } from "@/components/motion/animated-tabs";
import { ShimmerButton } from "@/components/motion/shimmer-button";
import { StatusPill } from "@/components/motion/status-pill";
import { ParticleLogo, SkyphoneMark } from "@/components/onboarding/particle-logo";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { translate } from "@/lib/i18n";
import type { LocaleBundle } from "@/lib/types";
import { cn } from "@/lib/utils";

type DemoScreen = "off" | "home" | "settings" | "wechat" | "acting" | "stopped";

interface OnboardingFlowProps {
  i18n: LocaleBundle;
  dark: boolean;
  isMac: boolean;
  /** 0-based step to jump directly into; undefined starts with the particle intro. */
  initialStep?: number;
  freezeIntroProgress?: number | null;
  onComplete: () => void;
}

const STEP_KEYS = ["connect", "command", "stop"] as const;

export function OnboardingFlow({
  i18n,
  dark,
  isMac,
  initialStep,
  freezeIntroProgress = null,
  onComplete,
}: OnboardingFlowProps) {
  const reduceMotion = useReducedMotion();
  const [phase, setPhase] = React.useState<"intro" | "steps">(
    initialStep === undefined ? "intro" : "steps",
  );
  const [step, setStep] = React.useState(() =>
    initialStep === undefined ? 0 : Math.max(0, Math.min(2, initialStep)),
  );
  const t = React.useCallback((key: string) => translate(i18n, key), [i18n]);
  const stepKey = STEP_KEYS[step];
  const shortcut = isMac ? "⌘," : "Ctrl+,";

  React.useEffect(() => {
    if (phase !== "intro") return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape" || e.key === "Enter" || e.key === " ") {
        e.preventDefault();
        e.stopPropagation();
        setPhase("steps");
      }
    };
    window.addEventListener("keydown", onKey, true);
    return () => window.removeEventListener("keydown", onKey, true);
  }, [phase]);

  const motionProps = reduceMotion
    ? { initial: false as const, animate: { opacity: 1 }, exit: { opacity: 0 } }
    : {
        initial: { opacity: 0, y: 10 },
        animate: { opacity: 1, y: 0 },
        exit: { opacity: 0, y: -8 },
      };

  return (
    <div
      data-testid="onboarding-overlay"
      data-phase={phase}
      data-step={step + 1}
      role="dialog"
      aria-modal="true"
      aria-label={t("guide.hello")}
      className={cn(
        "fixed inset-0 z-50 flex flex-col bg-background text-foreground",
        isMac && "rounded-xl",
      )}
    >
      <header
        data-tauri-drag-region
        className={cn(
          "drag-region relative z-10 flex h-12 shrink-0 items-center justify-between gap-3 border-b border-border bg-background/90 px-5 backdrop-blur-xl",
          isMac && "pl-[84px]",
        )}
      >
        <div data-tauri-drag-region className="flex min-w-0 items-center gap-2.5">
          <SkyphoneMark className="h-5 w-5 shrink-0" />
          <span className="text-[14px] font-semibold tracking-[-0.02em] text-foreground">
            skyphone
          </span>
          {phase === "steps" && (
            <>
              <span className="h-3.5 w-px bg-border" aria-hidden="true" />
              <span className="tabular font-mono text-[11px] text-muted-foreground">
                {translate(i18n, "guide.stepLabel", {
                  current: String(step + 1).padStart(2, "0"),
                  total: "03",
                })}
              </span>
            </>
          )}
        </div>

        {phase === "steps" && (
          <div className="no-drag flex items-center gap-2">
            <Badge variant="outline" className="hidden text-[10px] font-medium min-[520px]:inline-flex">
              {t("guide.demoBadge")}
            </Badge>
            <Button
              type="button"
              variant="ghost"
              size="sm"
              data-testid="guide-skip-btn"
              onClick={onComplete}
              className="h-7 px-2.5 text-[12px] text-muted-foreground hover:text-foreground"
            >
              {t("guide.skip")}
            </Button>
          </div>
        )}
      </header>

      {phase === "intro" ? (
        <div className="min-h-0 flex-1">
          <ParticleLogo
            dark={dark}
            freezeProgress={freezeIntroProgress}
            helloLabel={t("guide.hello")}
            taglineLabel={t("guide.tagline")}
            skipLabel={t("guide.skipIntro")}
            onSkip={() => setPhase("steps")}
            onComplete={() => setPhase("steps")}
          />
        </div>
      ) : (
        <div className="min-h-0 flex-1 overflow-y-auto">
          <div className="mx-auto flex min-h-full w-full max-w-[880px] flex-col justify-center px-5 py-4 min-[720px]:px-7">
            <div className="grid w-full grid-cols-1 items-center gap-5 min-[720px]:grid-cols-[minmax(0,0.88fr)_minmax(0,1.12fr)] min-[720px]:gap-7">
            <div className="flex min-w-0 flex-col justify-center">
              <div className="mb-3.5 flex items-center gap-2.5">
                <span className="flex h-6 w-6 shrink-0 items-center justify-center rounded-md border border-border bg-card text-foreground shadow-sm">
                  {stepKey === "connect" ? (
                    <Usb className="h-3 w-3" />
                  ) : stepKey === "command" ? (
                    <Sparkles className="h-3 w-3" />
                  ) : (
                    <Square className="h-2.5 w-2.5 fill-current" />
                  )}
                </span>
                <div className="flex flex-1 items-center gap-1.5" aria-hidden="true">
                  {STEP_KEYS.map((key, idx) => (
                    <span
                      key={key}
                      className={cn(
                        "h-1 rounded-full transition-all duration-250 ease-out",
                        idx === step
                          ? "w-7 bg-zinc-900 dark:bg-zinc-100"
                          : idx < step
                            ? "w-3 bg-zinc-400 dark:bg-zinc-600"
                            : "w-3 bg-secondary",
                      )}
                    />
                  ))}
                </div>
              </div>

              <AnimatePresence mode="wait" initial={false}>
                <motion.div
                  key={stepKey}
                  {...motionProps}
                  transition={{ duration: 0.2, ease: "easeOut" }}
                >
                  <h2
                    data-testid="guide-step-title"
                    className="text-[25px] font-semibold leading-[1.16] tracking-[-0.03em] text-foreground max-[680px]:text-[21px]"
                  >
                    {t(`guide.steps.${stepKey}.title`)}
                  </h2>
                  <p className="mt-2 max-w-[360px] text-[13px] leading-relaxed text-muted-foreground">
                    {t(`guide.steps.${stepKey}.desc`)}
                  </p>

                  <div className="mt-4 rounded-xl border border-border bg-secondary/45 px-3.5 py-2.5 text-[11.5px] leading-relaxed text-muted-foreground">
                    {stepKey === "connect" && (
                      <span>{t("guide.steps.connect.hint")}</span>
                    )}
                    {stepKey === "command" && (
                      <span className="flex items-center gap-2">
                        <Mic className="h-3.5 w-3.5 shrink-0 text-foreground" />
                        <span>{t("guide.steps.command.voice")}</span>
                      </span>
                    )}
                    {stepKey === "stop" && (
                      <div className="space-y-1.5">
                        <div className="flex items-center gap-2">
                          <Kbd>Esc</Kbd>
                          <span>{t("guide.steps.stop.stopHint")}</span>
                        </div>
                        <div className="flex items-center gap-2">
                          <Kbd>{shortcut}</Kbd>
                          <span>
                            {translate(i18n, "guide.steps.stop.settingsHint", { shortcut })}
                          </span>
                        </div>
                      </div>
                    )}
                  </div>
                </motion.div>
              </AnimatePresence>

              <div className="mt-5 flex flex-wrap items-center gap-2.5">
                {step > 0 && (
                  <Button
                    type="button"
                    variant="outline"
                    data-testid="guide-back-btn"
                    onClick={() => setStep((s) => Math.max(0, s - 1))}
                    className="h-9 gap-1 px-3 text-[12px]"
                  >
                    <ChevronLeft className="h-3.5 w-3.5" />
                    <span>{t("guide.back")}</span>
                  </Button>
                )}
                <ShimmerButton
                  data-testid="guide-next-btn"
                  onClick={() => {
                    if (step >= 2) onComplete();
                    else setStep((s) => s + 1);
                  }}
                  className="h-9 px-4 text-[12.5px]"
                >
                  <span>{step >= 2 ? t("guide.finish") : t("guide.next")}</span>
                  {step >= 2 ? (
                    <Check className="h-3.5 w-3.5" />
                  ) : (
                    <ArrowRight className="h-3.5 w-3.5" />
                  )}
                </ShimmerButton>
              </div>
            </div>

            <div className="min-w-0">
              <AnimatePresence mode="wait" initial={false}>
                <motion.div
                  key={stepKey}
                  {...motionProps}
                  transition={{ duration: 0.22, ease: "easeOut", delay: 0.03 }}
                >
                  {stepKey === "connect" && <ConnectDemo i18n={i18n} />}
                  {stepKey === "command" && <CommandDemo i18n={i18n} />}
                  {stepKey === "stop" && <StopDemo i18n={i18n} isMac={isMac} />}
                </motion.div>
              </AnimatePresence>
            </div>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}

function Kbd({ children }: { children: React.ReactNode }) {
  return (
    <kbd className="inline-flex shrink-0 items-center rounded border border-border bg-card px-1.5 py-0.5 font-mono text-[10px] font-medium text-foreground shadow-[0_1px_0_var(--hairline-strong)]">
      {children}
    </kbd>
  );
}

function DemoShell({
  header,
  metrics,
  children,
  footer,
  testId,
}: {
  header: React.ReactNode;
  metrics: string;
  children: React.ReactNode;
  footer?: React.ReactNode;
  testId: string;
}) {
  return (
    <section
      data-testid={testId}
      className="stage-canvas flex h-[344px] flex-col overflow-hidden rounded-2xl border border-border shadow-[var(--shadow-card)] max-[680px]:h-[314px]"
    >
      <div className="flex h-10 shrink-0 items-center justify-between gap-2 border-b border-border/70 bg-card/80 px-3.5 backdrop-blur">
        <div className="min-w-0 flex-1">{header}</div>
        <span className="tabular shrink-0 font-mono text-[10px] text-muted-foreground">
          {metrics}
        </span>
      </div>
      <div className="relative min-h-0 flex-1 p-3">{children}</div>
      {footer && (
        <div className="shrink-0 border-t border-border/70 bg-card/85 p-2.5">{footer}</div>
      )}
    </section>
  );
}

function DemoPhone({
  screen,
  i18n,
  compact = false,
}: {
  screen: DemoScreen;
  i18n: LocaleBundle;
  compact?: boolean;
}) {
  const t = (key: string) => translate(i18n, key);
  const reduceMotion = useReducedMotion();

  return (
    <div
      className={cn(
        "phone-rim relative aspect-[9/18.6] rounded-[24px] p-[4px]",
        compact ? "h-full max-h-[176px]" : "h-full max-h-[204px]",
      )}
    >
      <div className="relative h-full w-full overflow-hidden rounded-[20px] bg-zinc-50 text-zinc-900 dark:bg-zinc-950 dark:text-zinc-100">
        <div className="absolute left-1/2 top-1.5 z-10 h-2.5 w-9 -translate-x-1/2 rounded-full bg-black ring-1 ring-white/10" />
        <div className="flex items-center justify-between px-3 pb-1 pt-2 text-[7.5px] font-semibold">
          <span className="tabular font-mono">09:41</span>
          <span className="flex items-center gap-0.5 opacity-75">
            <span className="h-1 w-1 rounded-full bg-current" />
            <span className="h-1.5 w-2.5 rounded-[1px] border border-current" />
          </span>
        </div>

        <AnimatePresence mode="wait" initial={false}>
          {screen === "off" ? (
            <motion.div
              key="off"
              initial={{ opacity: 0 }}
              animate={{ opacity: 1 }}
              exit={{ opacity: 0 }}
              transition={{ duration: 0.18 }}
              className="flex h-[calc(100%-18px)] flex-col items-center justify-center gap-1.5 bg-zinc-950 text-zinc-500"
            >
              <Usb className="h-4 w-4" />
              <span className="px-2 text-center text-[8px]">USB</span>
            </motion.div>
          ) : screen === "settings" ? (
            <motion.div
              key="settings"
              initial={reduceMotion ? false : { opacity: 0, x: 14 }}
              animate={{ opacity: 1, x: 0 }}
              exit={{ opacity: 0 }}
              transition={{ duration: 0.2, ease: "easeOut" }}
              className="space-y-1.5 px-2 pt-1"
            >
              <div className="px-1 text-[10px] font-semibold">{t("guide.phone.settings")}</div>
              {[
                { label: t("guide.phone.network"), icon: Wifi, active: false },
                { label: t("guide.phone.display"), icon: Sparkles, active: true },
                { label: t("guide.phone.battery"), icon: Square, active: false },
              ].map((row) => (
                <div
                  key={row.label}
                  className={cn(
                    "relative flex items-center gap-1.5 overflow-hidden rounded-lg border px-1.5 py-1.5 text-[8px]",
                    row.active
                      ? "border-zinc-900/30 bg-zinc-900 text-white dark:border-white/30 dark:bg-zinc-100 dark:text-zinc-950"
                      : "border-zinc-200 bg-white dark:border-zinc-800 dark:bg-zinc-900",
                  )}
                >
                  <row.icon className="h-2.5 w-2.5 shrink-0" />
                  <span className="truncate">{row.label}</span>
                  {row.active && !reduceMotion && (
                    <span className="tap-ripple pointer-events-none absolute left-1/2 top-1/2 h-5 w-5 rounded-full border border-current" />
                  )}
                </div>
              ))}
            </motion.div>
          ) : screen === "wechat" ? (
            <motion.div
              key="wechat"
              initial={reduceMotion ? false : { opacity: 0, x: 14 }}
              animate={{ opacity: 1, x: 0 }}
              exit={{ opacity: 0 }}
              transition={{ duration: 0.2, ease: "easeOut" }}
              className="space-y-1.5 px-2 pt-1"
            >
              <div className="flex items-center justify-between gap-1 px-1">
                <span className="truncate text-[10px] font-semibold">WeChat</span>
                <span
                  aria-label={translate(i18n, "guide.phone.unread", { count: 3 })}
                  className="tabular shrink-0 whitespace-nowrap rounded-full bg-zinc-900 px-1 py-px font-mono text-[7px] leading-tight text-white dark:bg-zinc-100 dark:text-zinc-950"
                >
                  3
                </span>
              </div>
              {["09:38", "09:21", "08:54"].map((time, idx) => (
                <div
                  key={time}
                  className={cn(
                    "flex items-center gap-1.5 rounded-lg border px-1.5 py-1.5",
                    idx === 0
                      ? "border-zinc-900/25 bg-white shadow-sm dark:border-white/25 dark:bg-zinc-900"
                      : "border-zinc-200/80 bg-white/70 dark:border-zinc-800 dark:bg-zinc-900/60",
                  )}
                >
                  <span className="flex h-4 w-4 shrink-0 items-center justify-center rounded-md bg-zinc-900 text-white dark:bg-zinc-100 dark:text-zinc-950">
                    <MessageSquare className="h-2.5 w-2.5" />
                  </span>
                  <div className="min-w-0 flex-1 space-y-0.5">
                    <div className="h-1 w-3/4 rounded-full bg-zinc-400 dark:bg-zinc-600" />
                    <div className="h-1 w-1/2 rounded-full bg-zinc-200 dark:bg-zinc-700" />
                  </div>
                  <span className="tabular font-mono text-[7px] text-zinc-400">{time}</span>
                </div>
              ))}
            </motion.div>
          ) : (
            <motion.div
              key={`home-${screen}`}
              initial={reduceMotion ? false : { opacity: 0, scale: 0.97 }}
              animate={{ opacity: 1, scale: 1 }}
              exit={{ opacity: 0 }}
              transition={{ duration: 0.2, ease: "easeOut" }}
              className={cn(
                "space-y-2 px-2 pt-1 transition-opacity duration-200",
                screen === "stopped" && "opacity-55 grayscale",
              )}
            >
              <div className="rounded-lg bg-zinc-900 p-1.5 text-white dark:bg-zinc-100 dark:text-zinc-950">
                <div className="flex items-center gap-1">
                  <SkyphoneMark className="h-3 w-3 shrink-0" />
                  <span className="text-[8px] font-semibold">Skydive</span>
                </div>
                <div className="mt-1 h-1 w-4/5 rounded-full bg-current opacity-30" />
              </div>
              <div className="relative grid grid-cols-2 gap-1.5">
                {[
                  { label: t("guide.phone.messages"), icon: MessageSquare, dot: true },
                  { label: t("guide.phone.settings"), icon: Settings2, dot: false },
                  { label: t("guide.phone.camera"), icon: Camera, dot: false },
                  { label: t("guide.phone.photos"), icon: ImageIcon, dot: false },
                ].map((app, idx) => (
                  <div key={app.label} className="flex flex-col items-center gap-0.5">
                    <div
                      className={cn(
                        "relative flex h-6 w-6 items-center justify-center rounded-md border",
                        idx === 1 && screen === "acting"
                          ? "border-zinc-900 bg-zinc-900 text-white dark:border-white dark:bg-white dark:text-zinc-950"
                          : "border-zinc-200 bg-white dark:border-zinc-800 dark:bg-zinc-900",
                      )}
                    >
                      <app.icon className="h-3 w-3" />
                      {app.dot && (
                        <span className="absolute -right-0.5 -top-0.5 h-1.5 w-1.5 rounded-full bg-zinc-900 ring-1 ring-white dark:bg-zinc-100 dark:ring-zinc-950" />
                      )}
                      {screen === "acting" && idx === 1 && !reduceMotion && (
                        <span className="tap-ripple pointer-events-none absolute left-1/2 top-1/2 h-6 w-6 rounded-full border-2 border-zinc-900/60 dark:border-white/70" />
                      )}
                    </div>
                    <span className="max-w-full truncate text-[6px] opacity-75">{app.label}</span>
                  </div>
                ))}
              </div>
            </motion.div>
          )}
        </AnimatePresence>

        {screen !== "off" && (
          <div className="absolute bottom-1 left-1/2 h-0.5 w-10 -translate-x-1/2 rounded-full bg-current opacity-35" />
        )}
      </div>
    </div>
  );
}

function ConnectDemo({ i18n }: { i18n: LocaleBundle }) {
  const [state, setState] = React.useState<"searching" | "live">("searching");
  const timersRef = React.useRef<number[]>([]);
  const t = (key: string) => translate(i18n, key);

  const clearTimers = React.useCallback(() => {
    for (const id of timersRef.current) window.clearTimeout(id);
    timersRef.current = [];
  }, []);

  const replay = React.useCallback(() => {
    clearTimers();
    setState("searching");
    timersRef.current.push(window.setTimeout(() => setState("live"), 820));
  }, [clearTimers]);

  React.useEffect(() => {
    replay();
    return clearTimers;
  }, [replay, clearTimers]);

  return (
    <DemoShell
      testId="guide-demo-connect"
      header={
        <div className="flex min-w-0 items-center gap-2">
          <span className="truncate text-[11.5px] font-semibold text-foreground">
            {state === "live" ? t("guide.steps.connect.deviceName") : t("guide.steps.connect.waiting")}
          </span>
          {state === "live" && (
            <span className="hidden truncate text-[10px] text-muted-foreground min-[400px]:inline">
              {t("guide.steps.connect.deviceDetail")}
            </span>
          )}
        </div>
      }
      metrics={state === "live" ? "1080 × 2400 · 24 fps" : "— × —"}
      footer={
        <div className="flex items-center justify-between gap-2">
          <StatusPill
            label={
              state === "live"
                ? t("guide.steps.connect.streaming")
                : t("guide.steps.connect.searching")
            }
            tone={state === "live" ? "live" : "preview"}
            pulse={state !== "live"}
          />
          <Button
            type="button"
            variant="outline"
            size="sm"
            data-testid="demo-connect-replay"
            onClick={replay}
            className="h-7 gap-1.5 px-2.5 text-[11px]"
          >
            {state === "live" ? (
              <>
                <RefreshCw className="h-3 w-3" />
                <span>{t("guide.steps.connect.replay")}</span>
              </>
            ) : (
              <>
                <Loader2 className="h-3 w-3 animate-spin" />
                <span>{t("guide.steps.connect.action")}</span>
              </>
            )}
          </Button>
        </div>
      }
    >
      <div className="relative flex h-full items-center justify-center">
        <AnimatePresence mode="wait">
          {state === "searching" ? (
            <motion.div
              key="searching"
              initial={{ opacity: 0 }}
              animate={{ opacity: 1 }}
              exit={{ opacity: 0, scale: 0.95 }}
              transition={{ duration: 0.18 }}
              className="flex flex-col items-center gap-2 text-center"
            >
              <div className="relative flex h-12 w-12 items-center justify-center">
                <span className="absolute inset-0 animate-ping rounded-full border border-zinc-900/15 dark:border-white/15" />
                <span className="absolute inset-2 rounded-full border border-border" />
                <Usb className="h-4 w-4 text-foreground" />
              </div>
              <span className="text-[11.5px] font-medium text-muted-foreground">
                {t("guide.steps.connect.searching")}
              </span>
            </motion.div>
          ) : (
            <motion.div
              key="live"
              initial={{ opacity: 0, y: 14, scale: 0.94 }}
              animate={{ opacity: 1, y: 0, scale: 1 }}
              transition={{ duration: 0.28, ease: [0.16, 1, 0.3, 1] }}
              className="flex h-full items-center justify-center"
            >
              <DemoPhone screen="home" i18n={i18n} />
            </motion.div>
          )}
        </AnimatePresence>
      </div>
    </DemoShell>
  );
}

interface SimStep {
  key: string;
  screen?: DemoScreen;
}

function CommandDemo({ i18n }: { i18n: LocaleBundle }) {
  const t = (key: string) => translate(i18n, key);
  const [draft, setDraft] = React.useState("");
  const [activePrompt, setActivePrompt] = React.useState<string | null>(null);
  const [visibleCount, setVisibleCount] = React.useState(0);
  const [steps, setSteps] = React.useState<SimStep[]>([]);
  const [screen, setScreen] = React.useState<DemoScreen>("home");
  const [listening, setListening] = React.useState(false);
  const timersRef = React.useRef<number[]>([]);

  const clearTimers = React.useCallback(() => {
    for (const id of timersRef.current) window.clearTimeout(id);
    timersRef.current = [];
  }, []);

  React.useEffect(() => clearTimers, [clearTimers]);

  const runInstruction = React.useCallback(
    (text: string) => {
      const trimmed = text.trim();
      if (!trimmed) return;
      clearTimers();
      setListening(false);
      setActivePrompt(trimmed);
      setDraft("");
      setScreen("home");
      setVisibleCount(0);

      const settingsSample = t("guide.steps.command.samples.settings");
      const wechatSample = t("guide.steps.command.samples.wechat");
      let plan: SimStep[];
      if (trimmed === settingsSample || /settings|设置|設定|설정|einstellung|ajustes|réglages|настройк/i.test(trimmed)) {
        plan = [
          { key: "understand" },
          { key: "launchSettings", screen: "settings" },
          { key: "tapDisplay", screen: "settings" },
          { key: "done", screen: "settings" },
        ];
      } else if (trimmed === wechatSample || /wechat|微信/i.test(trimmed)) {
        plan = [
          { key: "understand" },
          { key: "launchWechat", screen: "wechat" },
          { key: "tapUnread", screen: "wechat" },
          { key: "done", screen: "wechat" },
        ];
      } else {
        plan = [
          { key: "understand" },
          { key: "customTap", screen: "acting" },
          { key: "done", screen: "home" },
        ];
      }
      setSteps(plan);
      plan.forEach((item, idx) => {
        timersRef.current.push(
          window.setTimeout(() => {
            setVisibleCount(idx + 1);
            if (item.screen) setScreen(item.screen);
          }, 220 + idx * 460),
        );
      });
    },
    [clearTimers, t],
  );

  const handleVoice = () => {
    clearTimers();
    setListening(true);
    timersRef.current.push(
      window.setTimeout(() => {
        runInstruction(t("guide.steps.command.samples.wechat"));
      }, 680),
    );
  };

  const samples = [
    t("guide.steps.command.samples.settings"),
    t("guide.steps.command.samples.wechat"),
  ];
  const running = visibleCount > 0 && visibleCount < steps.length;

  return (
    <DemoShell
      testId="guide-demo-command"
      header={
        <StatusPill
          label={
            listening
              ? t("guide.steps.command.listening")
              : running
                ? t("guide.steps.command.running")
                : t("guide.steps.command.timelineTitle")
          }
          tone={listening ? "voice" : running ? "acting" : "neutral"}
          pulse={listening || running}
        />
      }
      metrics={activePrompt ? `${String(Math.min(visibleCount, steps.length)).padStart(2, "0")} / ${String(steps.length).padStart(2, "0")}` : "00 / 00"}
      footer={
        <div className="space-y-1.5">
          <div className="flex items-center gap-1.5 rounded-xl border border-border bg-background p-1 transition-colors focus-within:border-zinc-900/35 dark:focus-within:border-white/35">
            <input
              type="text"
              data-testid="demo-command-input"
              value={draft}
              onChange={(e) => setDraft(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter" && !e.nativeEvent.isComposing) {
                  e.preventDefault();
                  runInstruction(draft);
                }
              }}
              placeholder={t("guide.steps.command.placeholder")}
              aria-label={t("guide.steps.command.placeholder")}
              className="min-w-0 flex-1 bg-transparent px-2 text-[11.5px] text-foreground placeholder:text-muted-foreground focus:outline-none [user-select:text]"
            />
            <button
              type="button"
              data-testid="demo-command-voice"
              onClick={handleVoice}
              aria-label={t("guide.steps.command.voice")}
              className={cn(
                "grid h-6 w-6 shrink-0 place-items-center rounded-md transition-colors",
                listening
                  ? "bg-zinc-900 text-white dark:bg-zinc-100 dark:text-zinc-950"
                  : "text-muted-foreground hover:bg-accent hover:text-foreground",
              )}
            >
              <Mic className="h-3 w-3" />
            </button>
            <button
              type="button"
              data-testid="demo-command-send"
              disabled={!draft.trim()}
              onClick={() => runInstruction(draft)}
              aria-label={t("guide.steps.command.send")}
              className="grid h-6 w-6 shrink-0 place-items-center rounded-md bg-zinc-900 text-white transition-all hover:bg-zinc-800 disabled:bg-secondary disabled:text-muted-foreground dark:bg-zinc-100 dark:text-zinc-950"
            >
              <ArrowUp className="h-3.5 w-3.5" />
            </button>
          </div>
          <div className="flex items-center gap-1 overflow-x-auto pb-0.5 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden">
            {samples.map((sample, i) => (
              <button
                key={sample}
                type="button"
                data-testid={`demo-sample-${i}`}
                onClick={() => runInstruction(sample)}
                className={cn(
                  "shrink-0 whitespace-nowrap rounded-full border px-2 py-0.5 text-[10px] font-medium transition-colors duration-150",
                  activePrompt === sample
                    ? "border-zinc-900/35 bg-zinc-900 text-white dark:border-white/35 dark:bg-zinc-100 dark:text-zinc-950"
                    : "border-border bg-card text-muted-foreground hover:border-zinc-900/30 hover:text-foreground dark:hover:border-white/30",
                )}
              >
                {sample}
              </button>
            ))}
          </div>
        </div>
      }
    >
      <div className="grid h-full grid-cols-[auto_minmax(0,1fr)] items-center gap-3">
        <DemoPhone screen={screen} i18n={i18n} compact />

        <div className="flex h-full min-w-0 flex-col justify-center rounded-xl border border-border/80 bg-card/80 p-2.5">
          {activePrompt === null ? (
            <div className="space-y-1 text-center">
              <Sparkles className="mx-auto h-4 w-4 text-muted-foreground" />
              <p className="text-[10.5px] leading-relaxed text-muted-foreground">
                {t("guide.steps.command.timelineEmpty")}
              </p>
            </div>
          ) : (
            <div className="min-w-0 space-y-1.5">
              <div className="truncate border-b border-border/70 pb-1.5 text-[10.5px] font-semibold text-foreground">
                {activePrompt}
              </div>
              <ol className="m-0 list-none space-y-1 p-0" data-testid="demo-timeline">
                <AnimatePresence initial={false}>
                  {steps.slice(0, visibleCount).map((item, idx) => {
                    const done = idx < visibleCount - 1 || visibleCount === steps.length;
                    return (
                      <motion.li
                        key={`${activePrompt}-${item.key}`}
                        initial={{ opacity: 0, y: 5 }}
                        animate={{ opacity: 1, y: 0 }}
                        transition={{ duration: 0.18, ease: "easeOut" }}
                        className="flex items-center gap-1.5 text-[10px] leading-snug"
                      >
                        <span className="tabular shrink-0 font-mono text-[9px] text-muted-foreground">
                          0{idx + 1}
                        </span>
                        {done ? (
                          <Check className="h-3 w-3 shrink-0 text-foreground" />
                        ) : (
                          <Loader2 className="h-3 w-3 shrink-0 animate-spin text-muted-foreground" />
                        )}
                        <span className="truncate text-foreground">
                          {t(`guide.steps.command.steps.${item.key}`)}
                        </span>
                      </motion.li>
                    );
                  })}
                </AnimatePresence>
              </ol>
            </div>
          )}
        </div>
      </div>
    </DemoShell>
  );
}

function StopDemo({ i18n, isMac }: { i18n: LocaleBundle; isMac: boolean }) {
  const t = (key: string) => translate(i18n, key);
  const [running, setRunning] = React.useState(true);
  const [actionCount, setActionCount] = React.useState(4);
  const [settingsPreview, setSettingsPreview] = React.useState(false);
  const [demoTheme, setDemoTheme] = React.useState("system");
  const [demoSpeed, setDemoSpeed] = React.useState("default");
  const shortcut = isMac ? "⌘," : "Ctrl+,";

  const stopTask = React.useCallback(() => {
    setRunning(false);
  }, []);

  React.useEffect(() => {
    if (!running) return;
    const id = window.setInterval(() => setActionCount((n) => n + 1), 900);
    return () => window.clearInterval(id);
  }, [running]);

  React.useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      const mod = e.metaKey || e.ctrlKey;
      if (mod && e.key === ",") {
        e.preventDefault();
        e.stopPropagation();
        setSettingsPreview((open) => !open);
      } else if (e.key === "Escape") {
        e.preventDefault();
        e.stopPropagation();
        if (settingsPreview) setSettingsPreview(false);
        else stopTask();
      }
    };
    window.addEventListener("keydown", onKeyDown, true);
    return () => window.removeEventListener("keydown", onKeyDown, true);
  }, [settingsPreview, stopTask]);

  return (
    <DemoShell
      testId="guide-demo-stop"
      header={
        <StatusPill
          label={
            running
              ? t("guide.steps.stop.running")
              : t("guide.steps.stop.stopped")
          }
          tone={running ? "acting" : "neutral"}
          pulse={running}
        />
      }
      metrics={`${running ? "ACTING" : "IDLE"} · ${String(actionCount).padStart(2, "0")}`}
      footer={
        <div className="flex flex-wrap items-center justify-between gap-2">
          {running ? (
            <Button
              type="button"
              variant="destructive"
              size="sm"
              data-testid="demo-stop-btn"
              onClick={stopTask}
              className="h-7 gap-1.5 px-2.5 text-[11px]"
            >
              <Square className="h-2.5 w-2.5 fill-current" />
              <span>{t("guide.steps.stop.stopButton")}</span>
              <kbd className="rounded border border-white/25 px-1 font-mono text-[9px] leading-tight opacity-85">
                esc
              </kbd>
            </Button>
          ) : (
            <Button
              type="button"
              variant="outline"
              size="sm"
              data-testid="demo-resume-btn"
              onClick={() => setRunning(true)}
              className="h-7 gap-1.5 px-2.5 text-[11px]"
            >
              <Play className="h-3 w-3 fill-current" />
              <span>{t("guide.steps.stop.runDemo")}</span>
            </Button>
          )}

          <Button
            type="button"
            variant="ghost"
            size="sm"
            data-testid="demo-settings-shortcut-btn"
            onClick={() => setSettingsPreview((v) => !v)}
            className="h-7 gap-1.5 px-2 text-[11px] text-muted-foreground hover:text-foreground"
          >
            <Settings2 className="h-3 w-3" />
            <span>{translate(i18n, "guide.steps.stop.openSettings", { shortcut })}</span>
          </Button>
        </div>
      }
    >
      <div className="relative flex h-full items-center justify-center">
        <DemoPhone screen={running ? "acting" : "stopped"} i18n={i18n} />

        <AnimatePresence>
          {settingsPreview && (
            <motion.div
              data-testid="demo-settings-popover"
              initial={{ opacity: 0, scale: 0.96, y: 6 }}
              animate={{ opacity: 1, scale: 1, y: 0 }}
              exit={{ opacity: 0, scale: 0.97, y: 4 }}
              transition={{ duration: 0.18, ease: "easeOut" }}
              className="absolute inset-x-2 bottom-1 rounded-xl border border-border bg-popover/95 p-3 shadow-[var(--shadow-popover)] backdrop-blur-md"
            >
              <div className="flex items-center justify-between gap-2">
                <div className="min-w-0">
                  <div className="text-[11.5px] font-semibold text-foreground">
                    {t("guide.steps.stop.settingsTitle")}
                  </div>
                  <div className="truncate text-[9.5px] text-muted-foreground">
                    {t("guide.steps.stop.settingsSubtitle")}
                  </div>
                </div>
                <Kbd>{shortcut}</Kbd>
              </div>
              <div className="mt-2.5 grid grid-cols-2 gap-2">
                <AnimatedTabs
                  id="guide-demo-theme-tabs"
                  ariaLabel={t("settings.theme")}
                  value={demoTheme}
                  onChange={setDemoTheme}
                  options={[
                    { value: "system", label: t("settings.themeOptions.system") },
                    { value: "light", label: t("settings.themeOptions.light") },
                    { value: "dark", label: t("settings.themeOptions.dark") },
                  ]}
                  className="[&_button]:h-5 [&_button]:px-1 [&_button]:text-[9.5px]"
                />
                <AnimatedTabs
                  id="guide-demo-speed-tabs"
                  ariaLabel={t("settings.speedTier")}
                  value={demoSpeed}
                  onChange={setDemoSpeed}
                  options={[
                    { value: "default", label: t("settings.speed.default") },
                    { value: "ultrafast", label: t("settings.speed.ultrafast") },
                  ]}
                  className="[&_button]:h-5 [&_button]:px-1 [&_button]:text-[9.5px]"
                />
              </div>
            </motion.div>
          )}
        </AnimatePresence>
      </div>
    </DemoShell>
  );
}
