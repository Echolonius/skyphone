import * as React from "react";
import { AnimatePresence, motion, useReducedMotion } from "motion/react";
import {
  ArrowLeft,
  Brain,
  CheckCircle2,
  Clock,
  Eye,
  Hand,
  Home,
  Keyboard,
  Loader2,
  MessageSquare,
  Mic,
  MousePointerClick,
  MoveUpRight,
  Play,
  RotateCw,
  Sparkles,
  Type,
} from "lucide-react";
import { AnimatedTabs } from "@/components/motion/animated-tabs";
import { BorderBeam } from "@/components/motion/border-beam";
import { NumberTicker } from "@/components/motion/number-ticker";
import { SpotlightCard } from "@/components/motion/spotlight-card";
import { Button } from "@/components/ui/button";
import { translate } from "@/lib/i18n";
import type { DesktopState, NoticeView } from "@/lib/types";
import { cn } from "@/lib/utils";

interface SessionPanelProps {
  state: DesktopState;
  retrying?: boolean;
  onPreviewAction: (command: NonNullable<NoticeView["action_command"]>) => void;
}

function ActionIcon({ kind }: { kind: string | null }) {
  const cls = "h-3.5 w-3.5";
  switch (kind) {
    case "click":
    case "tap_text":
    case "long_press":
      return <MousePointerClick className={cls} />;
    case "swipe":
    case "scroll":
    case "drag":
    case "fling":
    case "gesture":
      return <MoveUpRight className={cls} />;
    case "text":
      return <Type className={cls} />;
    case "wait":
      return <Clock className={cls} />;
    case "back":
      return <ArrowLeft className={cls} />;
    case "home":
      return <Home className={cls} />;
    case "press":
      return <Keyboard className={cls} />;
    case "launch_app":
      return <Play className={cls} />;
    case "stop":
      return <CheckCircle2 className={cls} />;
    default:
      return <Sparkles className={cls} />;
  }
}

export function SessionPanel({ state, retrying = false, onPreviewAction }: SessionPanelProps) {
  const { session } = state.view;
  const { i18n } = state;
  const t = (key: string) => translate(i18n, key);
  const reduceMotion = useReducedMotion();
  const [tab, setTab] = React.useState<"activity" | "logs">("activity");
  const logRef = React.useRef<HTMLPreElement>(null);

  React.useEffect(() => {
    if (tab === "logs" && logRef.current) {
      logRef.current.scrollTop = logRef.current.scrollHeight;
    }
  }, [session.logs, tab]);

  const isBusy =
    session.mode === "connecting" || session.mode === "reconnecting" || session.mode === "thinking";
  const ModeIcon =
    session.mode === "acting"
      ? Hand
      : session.mode === "listening"
        ? Mic
        : session.mode === "thinking"
          ? Brain
          : session.mode === "preview"
            ? session.preview_variant === "info"
              ? Eye
              : RotateCw
            : CheckCircle2;

  const formatTime = (ts: number) => {
    try {
      return new Date(ts).toLocaleTimeString(i18n.bcp47 || "en", { hour12: false });
    } catch {
      return new Date(ts).toLocaleTimeString("en-US", { hour12: false });
    }
  };

  const metrics = [
    { label: t("session.metrics.latency"), metric: session.metrics.latency, decimals: 0 },
    { label: t("session.metrics.fps"), metric: session.metrics.fps, decimals: 0 },
    { label: t("session.metrics.bitrate"), metric: session.metrics.bitrate, decimals: 1 },
  ];

  return (
    <div id="session-panel" className="flex min-h-0 flex-1 flex-col overflow-hidden p-3.5">
      <SpotlightCard
        id="session-state-card"
        className={cn(
          "shrink-0 rounded-xl border p-3 transition-colors duration-200",
          session.mode === "reconnecting" ||
          session.mode === "thinking" ||
          (session.mode === "preview" && session.preview_variant === "warning")
            ? "border-warning/25 bg-warning-soft"
            : session.mode === "acting" || session.mode === "listening"
              ? "border-zinc-900/25 bg-secondary/60 dark:border-white/20"
              : "border-border bg-secondary/45",
        )}
      >
        {session.mode === "acting" && <BorderBeam />}
        <div className="flex items-center gap-2.5">
          <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border border-border bg-card text-foreground shadow-sm">
            {isBusy ? <Loader2 className="h-4 w-4 animate-spin" /> : <ModeIcon className="h-4 w-4" />}
          </span>
          <div className="min-w-0 flex-1">
            <div className="text-[13px] font-semibold leading-snug text-foreground">
              {session.title}
            </div>
            <div className="text-[11px] leading-snug text-muted-foreground">{session.subtitle}</div>
          </div>
        </div>
        {session.preview_only && session.preview_action_command && (
          <Button
            id="preview-retry-btn"
            variant={session.preview_variant === "info" ? "default" : "secondary"}
            size="sm"
            disabled={retrying}
            onClick={() => onPreviewAction(session.preview_action_command!)}
            className={cn(
              "mt-2.5 w-full",
              session.preview_variant === "info" ? "shimmer-button font-semibold" : "bg-card",
            )}
          >
            {retrying ? (
              <Loader2 className="h-3 w-3 animate-spin" />
            ) : session.preview_action_command === "start_oauth" ? (
              <Sparkles className="h-3 w-3" />
            ) : (
              <RotateCw className="h-3 w-3" />
            )}
            <span className="truncate">
              {retrying ? t("session.previewRetrying") : session.preview_action_label}
            </span>
          </Button>
        )}
        {session.current_instruction && (
          <div className="mt-2.5 flex items-baseline gap-2 border-t border-border/80 pt-2 text-[11.5px]">
            <span className="shrink-0 text-[10px] font-semibold uppercase tracking-wider text-muted-foreground">
              {t("session.taskLabel")}
            </span>
            <span className="line-clamp-2 select-text break-words text-foreground">
              {session.current_instruction}
            </span>
          </div>
        )}
      </SpotlightCard>

      <div
        aria-label="Stream telemetry"
        className="mt-2.5 grid shrink-0 grid-cols-2 overflow-hidden rounded-xl border border-border bg-card xl:grid-cols-4"
      >
        {metrics.map(({ label, metric, decimals }, i) => (
          <div
            key={label}
            className={cn(
              "min-w-0 border-b border-border px-2.5 py-2 xl:border-b-0",
              i % 2 === 0 && "border-r",
              i === 1 && "xl:border-r",
            )}
          >
            <div className="truncate text-[10.5px] text-muted-foreground" title={label}>
              {label}
            </div>
            <div className="mt-0.5 flex items-baseline gap-1 text-[14px] font-semibold text-foreground">
              <NumberTicker value={metric.value} decimals={decimals} />
              <span className="truncate text-[10px] font-normal text-muted-foreground">
                {metric.unit}
              </span>
            </div>
          </div>
        ))}
        <div className="min-w-0 px-2.5 py-2">
          <div className="truncate text-[10.5px] text-muted-foreground">
            {t("session.metrics.resolution")}
          </div>
          <div className="tabular mt-0.5 truncate text-[12.5px] font-semibold text-foreground">
            {session.metrics.resolution}
          </div>
        </div>
      </div>

      <div className="mt-3 flex shrink-0 items-center justify-between gap-2">
        <AnimatedTabs
          id="session-tabs"
          ariaLabel={t("session.activity")}
          value={tab}
          onChange={(v) => setTab(v as "activity" | "logs")}
          options={[
            { value: "activity", label: t("session.activity") },
            { value: "logs", label: t("session.rawLogs") },
          ]}
          className="w-44 shrink-0"
        />
        <span className="tabular rounded-full border border-border bg-secondary px-2 py-0.5 text-[10.5px] font-medium text-muted-foreground">
          <NumberTicker value={session.action_count} />
        </span>
      </div>

      {tab === "activity" ? (
        <div
          id="action-stream"
          aria-live="polite"
          className="mt-2 flex min-h-[60px] flex-1 flex-col gap-1.5 overflow-y-auto pr-0.5"
        >
          {session.timeline.length === 0 ? (
            <div className="flex flex-1 flex-col items-center justify-center gap-1.5 rounded-xl border border-dashed border-border px-4 py-6 text-center text-[11px] text-muted-foreground">
              <Sparkles className="mb-1 h-4 w-4 text-muted-foreground/80" />
              <div className="text-[12px] font-medium text-foreground">{session.empty_title}</div>
              <div className="max-w-[250px] leading-relaxed">{session.empty_sub}</div>
            </div>
          ) : (
            <AnimatePresence initial={false}>
              {session.timeline.map((item) => (
                <motion.div
                  key={`${item.item_kind}-${item.id}`}
                  initial={reduceMotion ? false : { opacity: 0, y: 5 }}
                  animate={{ opacity: 1, y: 0 }}
                  transition={{ duration: 0.18, ease: "easeOut" }}
                  className={cn(
                    "flex items-start gap-2.5 rounded-lg border px-2.5 py-2",
                    item.item_kind === "task"
                      ? "border-border bg-secondary/60"
                      : item.failed
                        ? "border-danger/25 bg-danger-soft"
                        : "border-border bg-card",
                  )}
                >
                  <span
                    className={cn(
                      "mt-0.5 flex h-6 w-6 shrink-0 items-center justify-center rounded-md bg-secondary text-foreground",
                      item.failed && "bg-danger-soft text-danger",
                    )}
                  >
                    {item.item_kind === "task" ? (
                      <MessageSquare className="h-3.5 w-3.5" />
                    ) : (
                      <ActionIcon kind={item.action_kind} />
                    )}
                  </span>
                  <div className="min-w-0 flex-1">
                    <div className="select-text break-words text-[11.5px] font-medium leading-snug text-foreground">
                      {item.title}
                    </div>
                    <div className="mt-0.5 flex items-center gap-1.5 text-[10px] text-muted-foreground">
                      <span className="tabular font-mono">{formatTime(item.timestamp_ms)}</span>
                      {item.item_kind === "action" && (
                        <>
                          <span>·</span>
                          <span className={cn(item.failed ? "text-danger" : "text-foreground")}>
                            {item.failed ? t("session.actionFailed") : t("session.actionDone")}
                          </span>
                        </>
                      )}
                    </div>
                  </div>
                </motion.div>
              ))}
            </AnimatePresence>
          )}
        </div>
      ) : (
        <pre
          ref={logRef}
          id="raw-log-list"
          className="tabular mt-2 min-h-[60px] flex-1 select-text overflow-y-auto whitespace-pre-wrap break-all rounded-xl border border-border bg-secondary/55 p-2.5 font-mono text-[10.5px] leading-relaxed text-muted-foreground"
        >
          {session.logs}
        </pre>
      )}
    </div>
  );
}
