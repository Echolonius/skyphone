import * as React from "react";
import { ArrowUp, ChevronDown, Mic, MicOff, Square } from "lucide-react";
import { Button } from "@/components/ui/button";
import {
  DropdownMenu,
  DropdownMenuCheckboxItem,
  DropdownMenuContent,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { Tooltip, TooltipContent, TooltipTrigger } from "@/components/ui/tooltip";
import { translate } from "@/lib/i18n";
import type { DesktopState } from "@/lib/types";
import { cn } from "@/lib/utils";

interface ComposerProps {
  state: DesktopState;
  isMac: boolean;
  inputRef: React.RefObject<HTMLTextAreaElement | null>;
  onRequestAuth: () => void;
  onSend: (text: string) => Promise<boolean>;
  onToggleVoice: () => void;
  onSetMic: (mic: string) => void;
  onStop: () => void;
}

export function Composer({
  state,
  isMac,
  inputRef,
  onRequestAuth,
  onSend,
  onToggleVoice,
  onSetMic,
  onStop,
}: ComposerProps) {
  const { composer, settings } = state.view;
  const { i18n } = state;
  const t = (key: string) => translate(i18n, key);
  const [draft, setDraft] = React.useState("");
  const [sending, setSending] = React.useState(false);
  const mod = isMac ? "⌘" : "Ctrl+";

  const resize = React.useCallback(() => {
    const el = inputRef.current;
    if (!el) return;
    el.style.height = "auto";
    el.style.height = `${Math.min(el.scrollHeight, 112)}px`;
  }, [inputRef]);

  const handleSubmit = async (text: string) => {
    const trimmed = text.trim();
    if (!trimmed || !composer.can_type || sending) return;
    setSending(true);
    try {
      const ok = await onSend(trimmed);
      if (ok) {
        setDraft("");
        requestAnimationFrame(resize);
      }
    } finally {
      setSending(false);
    }
  };

  const showQuick =
    composer.can_type && !state.view.session.current_instruction && !draft.trim();

  return (
    <footer className="relative z-20 flex shrink-0 flex-col items-center gap-1.5 px-4 pb-2.5 pt-1">
      {showQuick && (
        <div
          id="quick-prompts"
          className="flex w-full max-w-[820px] items-center gap-1.5 overflow-x-auto pb-0.5 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden"
        >
          {composer.quick_prompts.map((chip) => (
            <button
              key={chip.label}
              type="button"
              onClick={() => void handleSubmit(chip.prompt)}
              className="h-6 shrink-0 whitespace-nowrap rounded-full border border-border bg-card px-2.5 text-[11px] font-medium text-muted-foreground transition-colors duration-150 hover:border-zinc-900/30 hover:text-foreground dark:hover:border-white/30"
            >
              {chip.label}
            </button>
          ))}
        </div>
      )}

      <div
        id="composer"
        className={cn(
          "flex w-full max-w-[820px] items-end gap-1.5 rounded-2xl border border-border bg-card p-1.5 shadow-[var(--shadow-card)] transition-all duration-200 ease-out focus-within:border-zinc-900/40 focus-within:ring-2 focus-within:ring-zinc-900/10 dark:focus-within:border-white/35 dark:focus-within:ring-white/10",
          composer.disabled && "opacity-75",
        )}
      >
        <div className="flex min-w-0 flex-1 items-end gap-2 pl-2">
          <textarea
            ref={inputRef}
            id="prompt-input"
            rows={1}
            value={draft}
            readOnly={composer.auth_required}
            disabled={!composer.auth_required && (!composer.can_type || sending)}
            data-auth-required={composer.auth_required || undefined}
            placeholder={composer.placeholder}
            aria-label={composer.placeholder}
            autoComplete="off"
            spellCheck={false}
            onClick={() => {
              if (composer.auth_required) onRequestAuth();
            }}
            onChange={(e) => {
              setDraft(e.target.value);
              resize();
            }}
            onKeyDown={(e) => {
              if (composer.auth_required) {
                if (e.key !== "Tab" && !(e.metaKey || e.ctrlKey)) {
                  e.preventDefault();
                  onRequestAuth();
                }
                return;
              }
              if (e.key === "Enter" && !e.shiftKey && !e.nativeEvent.isComposing) {
                e.preventDefault();
                void handleSubmit(draft);
              }
            }}
            className={cn(
              "max-h-[112px] min-h-[30px] min-w-0 flex-1 resize-none border-none bg-transparent py-1.5 text-[12.5px] leading-relaxed text-foreground placeholder:text-muted-foreground focus:outline-none focus-visible:outline-none disabled:cursor-not-allowed [user-select:text]",
              composer.auth_required && "cursor-pointer read-only:cursor-pointer",
            )}
          />
          <Tooltip>
            <TooltipTrigger asChild>
              <button
                id="send-btn"
                type="button"
                disabled={!composer.auth_required && (!composer.can_type || !draft.trim() || sending)}
                onClick={() => {
                  if (composer.auth_required) {
                    onRequestAuth();
                    return;
                  }
                  void handleSubmit(draft);
                }}
                aria-label={composer.auth_required ? composer.placeholder : t("composer.send")}
                className={cn(
                  "grid h-8 w-8 shrink-0 place-items-center rounded-lg bg-zinc-900 text-white transition-all duration-150 hover:bg-zinc-800 active:scale-95 disabled:cursor-not-allowed disabled:bg-secondary disabled:text-muted-foreground dark:bg-zinc-100 dark:text-zinc-950 dark:hover:bg-white",
                  composer.auth_required &&
                    "bg-secondary text-muted-foreground hover:bg-accent hover:text-foreground dark:bg-secondary dark:text-muted-foreground dark:hover:bg-accent dark:hover:text-foreground",
                )}
              >
                <ArrowUp className="h-4 w-4" strokeWidth={2} />
              </button>
            </TooltipTrigger>
            <TooltipContent>
              {composer.auth_required ? composer.placeholder : `${t("composer.send")} (⏎)`}
            </TooltipContent>
          </Tooltip>
        </div>

        <div
          className={cn(
            "flex h-8 shrink-0 items-center overflow-hidden rounded-lg border border-border bg-card transition-colors",
            composer.voice_active && "border-zinc-900/30 bg-secondary dark:border-white/30",
          )}
        >
          <Tooltip>
            <TooltipTrigger asChild>
              <button
                id="voice-btn"
                type="button"
                disabled={!composer.auth_required && composer.voice_disabled}
                data-auth-required={composer.auth_required || undefined}
                onClick={() => {
                  if (composer.auth_required) {
                    onRequestAuth();
                    return;
                  }
                  onToggleVoice();
                }}
                aria-pressed={composer.voice_active}
                aria-label={composer.voice_title}
                className={cn(
                  "grid h-full w-8 place-items-center transition-colors hover:bg-accent disabled:cursor-not-allowed disabled:opacity-40",
                  composer.auth_required && "opacity-50 hover:opacity-100",
                  composer.voice_active && "bg-zinc-900 text-white hover:bg-zinc-800 dark:bg-zinc-100 dark:text-zinc-950",
                )}
              >
                {composer.voice_active ? (
                  <MicOff className="h-3.5 w-3.5" />
                ) : (
                  <Mic className="h-3.5 w-3.5" />
                )}
              </button>
            </TooltipTrigger>
            <TooltipContent>{composer.voice_title}</TooltipContent>
          </Tooltip>

          <DropdownMenu>
            <DropdownMenuTrigger asChild>
              <button
                id="mic-source-btn"
                type="button"
                disabled={!composer.auth_required && composer.mic_disabled}
                data-auth-required={composer.auth_required || undefined}
                onPointerDownCapture={(e) => {
                  if (composer.auth_required) {
                    e.preventDefault();
                    e.stopPropagation();
                    onRequestAuth();
                  }
                }}
                onClickCapture={(e) => {
                  if (composer.auth_required) {
                    e.preventDefault();
                    e.stopPropagation();
                  }
                }}
                className={cn(
                  "flex h-full max-w-[160px] items-center gap-1 border-l border-border px-2 text-[11px] font-medium text-muted-foreground transition-colors hover:bg-accent hover:text-foreground disabled:cursor-not-allowed disabled:opacity-40",
                  composer.auth_required && "opacity-50 hover:opacity-100",
                )}
              >
                {composer.voice_active && (
                  <span className="flex items-center gap-[2px]" aria-hidden="true">
                    {[0, 1, 2].map((i) => (
                      <span
                        key={i}
                        className="wave-bar"
                        style={{ animationDelay: `${i * 0.15}s`, height: `${5 + i * 2}px` }}
                      />
                    ))}
                  </span>
                )}
                <span className="truncate">{composer.mic_label}</span>
                <ChevronDown className="h-3 w-3 shrink-0" />
              </button>
            </DropdownMenuTrigger>
            <DropdownMenuContent align="end" className="w-52">
              <DropdownMenuCheckboxItem
                checked={settings.mic === "computer"}
                onCheckedChange={() => onSetMic("computer")}
              >
                {t("composer.mic.computer")}
              </DropdownMenuCheckboxItem>
              <DropdownMenuCheckboxItem
                checked={settings.mic === "phone"}
                disabled={settings.phone_mic_disabled}
                onCheckedChange={() => onSetMic("phone")}
              >
                {t("composer.mic.phone")}
              </DropdownMenuCheckboxItem>
            </DropdownMenuContent>
          </DropdownMenu>
        </div>

        {composer.stop_visible && (
          <Button
            id="stop-btn"
            variant="destructive"
            onClick={onStop}
            className="h-8 shrink-0 gap-1.5 px-2.5 text-[11.5px]"
          >
            <Square className="h-3 w-3 fill-current" />
            <span>{t("composer.stop")}</span>
            <kbd className="rounded border border-white/25 px-1 font-sans text-[9.5px] leading-tight opacity-85">
              esc
            </kbd>
          </Button>
        )}
      </div>

      <div className="flex flex-wrap items-center justify-center gap-x-3 gap-y-0.5 text-[10px] text-muted-foreground">
        <span>
          <Kbd>⏎</Kbd> {t("composer.shortcuts.send")}
        </span>
        <span>
          <Kbd>⇧⏎</Kbd> {t("composer.shortcuts.newline")}
        </span>
        <span>
          <Kbd>{mod}/</Kbd> {t("composer.shortcuts.focus")}
        </span>
        <span>
          <Kbd>{mod},</Kbd> {t("composer.shortcuts.settings")}
        </span>
      </div>
    </footer>
  );
}

function Kbd({ children }: { children: React.ReactNode }) {
  return (
    <kbd className="mr-1 inline-block rounded border border-border bg-secondary px-1 py-px font-sans text-[9.5px] font-medium text-muted-foreground">
      {children}
    </kbd>
  );
}
