import { useEffect, useId, useRef, useState } from 'react'
import type { ButtonHTMLAttributes, ReactNode } from 'react'
import { Check, Copy, Loader2, X } from 'lucide-react'
import { copyText } from '../lib/api'

export type Tone = 'mint' | 'amber' | 'rose' | 'sky' | 'violet' | 'zinc'

const toneClasses: Record<Tone, string> = {
  mint: 'bg-emerald-400/10 text-emerald-300 ring-emerald-400/25',
  amber: 'bg-amber-400/10 text-amber-300 ring-amber-400/25',
  rose: 'bg-rose-400/10 text-rose-300 ring-rose-400/25',
  sky: 'bg-sky-400/10 text-sky-300 ring-sky-400/25',
  violet: 'bg-violet-400/10 text-violet-300 ring-violet-400/25',
  zinc: 'bg-slate-400/10 text-slate-300 ring-slate-400/20',
}

export function Badge({
  children,
  tone = 'zinc',
  className = '',
  dot = false,
}: {
  children: ReactNode
  tone?: Tone
  className?: string
  dot?: boolean
}) {
  return (
    <span
      className={`inline-flex items-center gap-1.5 rounded-full px-2 py-0.5 text-[11px] font-semibold tracking-wide ring-1 ring-inset ${toneClasses[tone]} ${className}`}
    >
      {dot && <span className="h-1.5 w-1.5 rounded-full bg-current" />}
      {children}
    </span>
  )
}

export function DecisionBadge({ decision }: { decision?: string }) {
  if (decision === 'ALLOW') return <Badge tone="mint">ALLOW</Badge>
  if (decision === 'ASK') return <Badge tone="amber">NEEDS APPROVAL</Badge>
  if (decision === 'DENY') return <Badge tone="rose">DENIED</Badge>
  return <Badge>{decision ?? '—'}</Badge>
}

export function StatusBadge({ status }: { status?: string | null }) {
  const s = status ?? 'UNKNOWN'
  if (s === 'PENDING' || s === 'AWAITING_APPROVAL') return <Badge tone="amber" dot>{s.replace('_', ' ')}</Badge>
  if (s === 'APPROVED' || s === 'EXECUTED' || s === 'ACTIVE' || s === 'COMPLETED') {
    return <Badge tone="mint" dot>{s.replace('_', ' ')}</Badge>
  }
  if (s === 'DENIED' || s === 'FAILED' || s === 'DISABLED') return <Badge tone="rose" dot>{s.replace('_', ' ')}</Badge>
  if (s === 'EXPIRED' || s === 'CANCELLED') return <Badge tone="zinc" dot>{s.replace('_', ' ')}</Badge>
  return <Badge dot>{s.replace('_', ' ')}</Badge>
}

type ButtonVariant = 'primary' | 'secondary' | 'ghost' | 'danger' | 'success' | 'warning'
type ButtonSize = 'sm' | 'md' | 'lg'

const variantClasses: Record<ButtonVariant, string> = {
  primary: 'bg-emerald-400 text-emerald-950 hover:bg-emerald-300 font-semibold',
  secondary: 'bg-white/[0.04] text-slate-100 hover:bg-white/[0.08] ring-1 ring-inset ring-white/10',
  ghost: 'text-slate-300 hover:bg-white/[0.06] hover:text-white',
  danger: 'bg-rose-500/15 text-rose-200 hover:bg-rose-500/25 ring-1 ring-inset ring-rose-400/25',
  success: 'bg-emerald-400/15 text-emerald-200 hover:bg-emerald-400/25 ring-1 ring-inset ring-emerald-400/30',
  warning: 'bg-amber-400/15 text-amber-200 hover:bg-amber-400/25 ring-1 ring-inset ring-amber-400/30',
}

const sizeClasses: Record<ButtonSize, string> = {
  sm: 'h-8 px-3 text-xs gap-1.5',
  md: 'h-9.5 px-4 text-sm gap-2',
  lg: 'h-11 px-5 text-sm gap-2',
}

export function Button({
  variant = 'secondary',
  size = 'md',
  loading = false,
  className = '',
  children,
  disabled,
  ...rest
}: ButtonHTMLAttributes<HTMLButtonElement> & {
  variant?: ButtonVariant
  size?: ButtonSize
  loading?: boolean
}) {
  return (
    <button
      {...rest}
      aria-busy={loading || undefined}
      disabled={disabled || loading}
      className={`inline-flex shrink-0 cursor-pointer items-center justify-center rounded-lg transition-colors focus:outline-none focus-visible:ring-2 focus-visible:ring-emerald-400/60 disabled:cursor-not-allowed disabled:opacity-50 ${variantClasses[variant]} ${sizeClasses[size]} ${className}`}
    >
      {loading && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
      {children}
    </button>
  )
}

export function PageHeader({
  title,
  description,
  actions,
}: {
  title: string
  description?: ReactNode
  actions?: ReactNode
}) {
  return (
    <div className="mb-6 flex flex-wrap items-start justify-between gap-4 border-b border-white/[0.08] pb-5">
      <div className="min-w-0">
        <h1 className="text-[20px] font-semibold tracking-tight text-white">{title}</h1>
        {description && <p className="mt-1 max-w-3xl text-[13px] leading-relaxed text-slate-400">{description}</p>}
      </div>
      {actions && <div className="ml-auto flex shrink-0 flex-wrap items-center justify-end gap-2 self-center">{actions}</div>}
    </div>
  )
}

export function Panel({
  children,
  className = '',
  soft = false,
}: {
  children: ReactNode
  className?: string
  soft?: boolean
}) {
  return <div className={`${soft ? 'panel-soft' : 'panel'} ${className}`}>{children}</div>
}

export function Spinner({ className = '' }: { className?: string }) {
  return <Loader2 className={`h-4 w-4 animate-spin text-slate-400 ${className}`} />
}

export function LoadingBlock({ label = 'Loading…' }: { label?: string }) {
  return (
    <div className="flex items-center justify-center gap-2 py-14 text-sm text-slate-400">
      <Spinner /> {label}
    </div>
  )
}

export function EmptyState({
  icon,
  title,
  description,
  action,
}: {
  icon?: ReactNode
  title: string
  description?: ReactNode
  action?: ReactNode
}) {
  return (
    <div className="flex flex-col items-center justify-center gap-3 px-6 py-14 text-center">
      {icon && (
        <div className="flex h-11 w-11 items-center justify-center rounded-xl bg-white/[0.04] text-slate-400 ring-1 ring-inset ring-white/10">
          {icon}
        </div>
      )}
      <div>
        <p className="text-sm font-medium text-slate-200">{title}</p>
        {description && <p className="mx-auto mt-1 max-w-md text-[13px] leading-relaxed text-slate-400">{description}</p>}
      </div>
      {action}
    </div>
  )
}

export function Alert({
  tone = 'zinc',
  children,
  className = '',
}: {
  tone?: Tone
  children: ReactNode
  className?: string
}) {
  const styles: Record<Tone, string> = {
    mint: 'border-emerald-400/25 bg-emerald-400/[0.07] text-emerald-100',
    amber: 'border-amber-400/25 bg-amber-400/[0.07] text-amber-100',
    rose: 'border-rose-400/25 bg-rose-400/[0.07] text-rose-100',
    sky: 'border-sky-400/25 bg-sky-400/[0.07] text-sky-100',
    violet: 'border-violet-400/25 bg-violet-400/[0.07] text-violet-100',
    zinc: 'border-white/10 bg-white/[0.04] text-slate-200',
  }
  return (
    <div
      role={tone === 'rose' ? 'alert' : 'status'}
      aria-live={tone === 'rose' ? 'assertive' : 'polite'}
      className={`rounded-xl border px-3.5 py-2.5 text-[13px] leading-relaxed ${styles[tone]} ${className}`}
    >
      {children}
    </div>
  )
}

export function Toggle({
  checked,
  onChange,
  label,
  disabled = false,
}: {
  checked: boolean
  onChange: (next: boolean) => void
  label?: string
  disabled?: boolean
}) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={label}
      disabled={disabled}
      onClick={() => onChange(!checked)}
      className={`relative inline-flex h-5.5 w-10 shrink-0 cursor-pointer items-center rounded-full transition-colors before:absolute before:-inset-2.5 before:content-[''] focus:outline-none focus-visible:ring-2 focus-visible:ring-emerald-400/60 disabled:cursor-not-allowed disabled:opacity-50 ${
        checked ? 'bg-emerald-400' : 'bg-slate-700'
      }`}
    >
      <span
        className={`inline-block h-4 w-4 transform rounded-full bg-white shadow transition-transform ${
          checked ? 'translate-x-5.5' : 'translate-x-0.75'
        }`}
      />
    </button>
  )
}

export function CopyButton({
  text,
  label,
  size = 'sm',
  variant = 'secondary',
  className = '',
}: {
  text: string
  label?: string
  size?: ButtonSize
  variant?: ButtonVariant
  className?: string
}) {
  const [copied, setCopied] = useState(false)
  useEffect(() => {
    if (!copied) return
    const t = setTimeout(() => setCopied(false), 1400)
    return () => clearTimeout(t)
  }, [copied])
  return (
    <Button
      type="button"
      variant={variant}
      size={size}
      className={className}
      onClick={async () => {
        const ok = await copyText(text)
        if (ok) setCopied(true)
      }}
      title="Copy to clipboard"
    >
      {copied ? <Check className="h-3.5 w-3.5 text-emerald-300" /> : <Copy className="h-3.5 w-3.5" />}
      {label && <span>{copied ? 'Copied' : label}</span>}
    </Button>
  )
}

export function JsonBlock({
  value,
  className = '',
  maxHeight = 'max-h-72',
}: {
  value: unknown
  className?: string
  maxHeight?: string
}) {
  const text = typeof value === 'string' ? value : JSON.stringify(value, null, 2)
  return <pre className={`code-block ${maxHeight} overflow-auto ${className}`}>{text}</pre>
}

export function Modal({
  open,
  onClose,
  title,
  subtitle,
  children,
  wide = false,
}: {
  open: boolean
  onClose: () => void
  title: string
  subtitle?: ReactNode
  children: ReactNode
  wide?: boolean
}) {
  const titleId = useId()
  const subtitleId = useId()
  const dialogRef = useRef<HTMLDivElement>(null)
  const onCloseRef = useRef(onClose)
  useEffect(() => {
    onCloseRef.current = onClose
  }, [onClose])

  useEffect(() => {
    if (!open) return
    const previouslyFocused = document.activeElement as HTMLElement | null
    const previousOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    dialogRef.current?.focus()

    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        e.stopPropagation()
        onCloseRef.current()
        return
      }
      if (e.key !== 'Tab' || !dialogRef.current) return
      const focusables = Array.from(
        dialogRef.current.querySelectorAll<HTMLElement>(
          'a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])',
        ),
      )
      if (focusables.length === 0) return
      const first = focusables[0]
      const last = focusables[focusables.length - 1]
      if (e.shiftKey && document.activeElement === first) {
        e.preventDefault()
        last.focus()
      } else if (!e.shiftKey && document.activeElement === last) {
        e.preventDefault()
        first.focus()
      }
    }
    window.addEventListener('keydown', onKey)
    return () => {
      window.removeEventListener('keydown', onKey)
      document.body.style.overflow = previousOverflow
      previouslyFocused?.focus?.()
    }
  }, [open])

  if (!open) return null
  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center p-4">
      <div className="absolute inset-0 bg-black/70 backdrop-blur-sm" onClick={() => onCloseRef.current()} />
      <div
        ref={dialogRef}
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-describedby={subtitle ? subtitleId : undefined}
        tabIndex={-1}
        className={`panel animate-fade-up relative z-10 max-h-[90vh] w-full overflow-y-auto p-5 outline-none sm:p-6 ${wide ? 'max-w-2xl' : 'max-w-lg'}`}
      >
        <div className="mb-4 flex items-start justify-between gap-4">
          <div>
            <h2 id={titleId} className="text-base font-semibold text-white">{title}</h2>
            {subtitle && <p id={subtitleId} className="mt-1 text-[13px] leading-relaxed text-slate-400">{subtitle}</p>}
          </div>
          <button
            type="button"
            onClick={onClose}
            className="flex h-9 w-9 shrink-0 cursor-pointer items-center justify-center rounded-lg text-slate-400 transition-colors hover:bg-white/[0.06] hover:text-white focus-visible:ring-2 focus-visible:ring-emerald-400/60"
            aria-label="Close"
          >
            <X className="h-4 w-4" />
          </button>
        </div>
        {children}
      </div>
    </div>
  )
}

export function Skeleton({ className = '' }: { className?: string }) {
  return <div className={`shimmer rounded-lg ${className}`} />
}

export function SectionTitle({
  title,
  subtitle,
  action,
}: {
  title: string
  subtitle?: string
  action?: ReactNode
}) {
  return (
    <div className="mb-3 flex items-end justify-between gap-3">
      <div>
        <h2 className="text-[13px] font-semibold uppercase tracking-[0.08em] text-slate-300">{title}</h2>
        {subtitle && <p className="mt-0.5 text-xs text-slate-500">{subtitle}</p>}
      </div>
      {action}
    </div>
  )
}
