// The plugin's settings section on DSH's Plugins page. Plain JavaScript: DSH serves this file as it is.
window.__ModuleLoader__.load({
  id: '@local/dsh-android-companion',
  factory: (require) => {
    const React = require('react')
    const ReactDOM = require('react-dom')
    const h = React.createElement
    const PACKAGE = '@local/dsh-android-companion'
    const ENTRY = 'dsh-android-companion'
    const MB = 1024 * 1024

    // An address may be pasted with its scheme and port.
    const splitAddress = (text) => {
      const [, name, port] = /^(.*?)(?::(\d+))?$/.exec((text ?? '').trim().replace(/^https?:\/\//i, '').replace(/\/+$/, ''))
      return { name, port: port === undefined ? undefined : Number(port) }
    }

    const isTailscaleIp = (name) => {
      const parts = name.split('.').map(Number)
      return /^\d{1,3}(\.\d{1,3}){3}$/.test(name) && parts.every(part => part <= 255) && parts[0] === 100 && parts[1] >= 64 && parts[1] <= 127
    }

    const FIELDS = [
      {
        key: 'allowedLogin', label: 'Allowed Tailscale login',
        help: [
          'The Tailscale account your phone is signed in to, usually an email address. Every other account is refused.',
          '',
          'To find it, run these in a terminal on this computer:',
          '  tailscale ip -4',
          '  tailscale whois <that IP>',
          'and copy "Name" under "User".',
          '',
          'The Tailscale app on your phone shows the account it is signed in to.',
        ].join('\n'),
        show: value => value ?? '', read: text => text.trim(),
      },
      {
        key: 'publicHost', label: 'Tailscale Serve address',
        help: [
          "This computer's Tailscale name or its Tailscale IP. No https:// needed.",
          '',
          'Name (recommended), like desktop.tailnet.ts.net:',
          '  "tailscale serve status" shows it, or run "tailscale whois <this computer\'s IP>" and copy "Name" under "Machine".',
          '',
          'IP, like 100.x.y.z:',
          '  run "tailscale ip -4".',
          '',
          'Both are also listed at login.tailscale.com/admin/machines.',
        ].join('\n'),
        show: value => splitAddress(value).name,
        read: text => {
          const { name } = splitAddress(text)
          if (/^[\d.]+$/.test(name) && !isTailscaleIp(name)) throw new Error('Use this computer\'s Tailscale IP, which starts with 100.')
          return name
        },
      },
      {
        key: 'publicPort', label: 'Port',
        help: [
          '8443 unless you chose another.',
          '',
          'With a name: the HTTPS port of Tailscale Serve, the number after --https= in the serve command. "tailscale serve status" shows it at the end of the address.',
          '',
          'With an IP: the port this plugin listens on. Tailscale Serve must not be using it.',
        ].join('\n'),
        show: (value, all) => String(value ?? splitAddress(all.publicHost).port ?? 8443),
        read: text => {
          const port = Number(text)
          if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('The port must be a whole number from 1 to 65535.')
          return port
        },
      },
      {
        key: 'maxUploadBytes', label: 'Largest upload (MB)',
        help: [
          'The largest single photo, video or file the phone may send, from 1 to 200 MB.',
          '',
          'DSH keeps its copies under the "attachments" folder in your DSH home.',
        ].join('\n'),
        show: value => (value === undefined ? '' : String(Math.round(value / MB))),
        read: text => {
          const size = Number(text)
          if (!Number.isInteger(size) || size < 1 || size > 200) throw new Error('The largest upload must be a whole number from 1 to 200.')
          return size * MB
        },
      },
    ]

    const text = { color: 'var(--dsw-alias-label-primary)', fontSize: 13, lineHeight: '20px' }
    const muted = { ...text, color: 'var(--dsw-alias-label-secondary)', fontSize: 12, margin: 0 }
    const input = {
      ...text, height: 32, padding: '0 10px', borderRadius: 8, background: 'transparent',
      border: '1px solid var(--dsw-alias-border-l1)', width: '100%', boxSizing: 'border-box',
    }
    const button = (primary, disabled) => ({
      ...text, height: 30, padding: '0 14px', borderRadius: 8, cursor: disabled ? 'default' : 'pointer', opacity: disabled ? 0.5 : 1,
      border: primary ? 'none' : '1px solid var(--dsw-alias-border-l1)',
      background: primary ? 'var(--dsw-alias-button-primary-fill)' : 'transparent',
      color: primary ? 'var(--dsw-alias-label-primary-foreground)' : 'var(--dsw-alias-label-primary)',
    })

    const CSS = [
      '.dshac-info{display:inline-flex;align-items:center;justify-content:center;flex:none;width:15px;height:15px;padding:0;cursor:help;border-radius:50%;corner-shape:round;background:transparent;border:1px solid var(--dsw-alias-label-secondary);color:var(--dsw-alias-label-secondary);transition:color 140ms,border-color 140ms,background 140ms}',
      '.dshac-info:hover,.dshac-info:focus-visible{outline:none;color:#0a84ff;border-color:#0a84ff;background:rgba(10,132,255,.12)}',
      '.dshac-card{position:fixed;z-index:90;width:max-content;max-width:min(340px,calc(100vw - 20px));box-sizing:border-box;padding:10px 12px;font-size:12px;line-height:1.6;white-space:pre-wrap;overflow-wrap:break-word;border-radius:10px;border:1px solid var(--dsw-alias-border-l1);background:var(--dsw-alias-bg-base);color:var(--dsw-alias-label-primary);box-shadow:0 10px 30px rgba(0,0,0,.35)}',
    ].join('')

    // A small "i" whose card opens on hover, keyboard focus or tap. Modelled on the hint button of
    // dsh-free-search (MIT, https://github.com/DDDMUC/dsh-free-search).
    function InfoTip({ label, text }) {
      const id = React.useId()
      const [open, setOpen] = React.useState(false)
      const [position, setPosition] = React.useState(null)
      const button = React.useRef(null)
      const card = React.useRef(null)
      const timer = React.useRef(undefined)
      const pointer = React.useRef('mouse')
      // The short delays let the pointer cross to the card, to select a command in it.
      const later = (next) => {
        clearTimeout(timer.current)
        timer.current = setTimeout(() => setOpen(next), next ? 150 : 200)
      }
      React.useEffect(() => () => clearTimeout(timer.current), [])
      React.useLayoutEffect(() => {
        if (!open) return setPosition(null)
        const place = () => {
          const anchor = button.current.getBoundingClientRect()
          const { width, height } = card.current.getBoundingClientRect()
          const left = Math.max(10, Math.min(anchor.left, window.innerWidth - width - 10))
          const below = anchor.bottom + 6
          const top = below + height > window.innerHeight - 10 ? Math.max(10, anchor.top - height - 6) : below
          setPosition({ left, top })
        }
        const escape = (event) => { if (event.key === 'Escape') setOpen(false) }
        place()
        window.addEventListener('resize', place)
        window.addEventListener('scroll', place, true)
        document.addEventListener('keydown', escape, true)
        return () => {
          window.removeEventListener('resize', place)
          window.removeEventListener('scroll', place, true)
          document.removeEventListener('keydown', escape, true)
        }
      }, [open])
      const hover = {
        onPointerEnter: (event) => { if (event.pointerType === 'mouse') later(true) },
        onPointerLeave: (event) => { if (event.pointerType === 'mouse') later(false) },
      }
      return h(React.Fragment, null,
        h('button', {
          type: 'button', className: 'dshac-info', ref: button, 'aria-label': 'About ' + label,
          'aria-expanded': open, 'aria-describedby': open ? id : undefined, ...hover,
          onPointerDown: (event) => { pointer.current = event.pointerType },
          onClick: (event) => { if (pointer.current === 'touch' || event.detail === 0) setOpen(value => !value) },
          onFocus: () => setOpen(true),
          onBlur: () => later(false),
        }, h('svg', { viewBox: '0 0 10 10', width: 10, height: 10, 'aria-hidden': true },
          h('circle', { cx: 5, cy: 2.4, r: 1.05, fill: 'currentColor' }),
          h('rect', { x: 4.05, y: 4.2, width: 1.9, height: 4.3, rx: 0.95, fill: 'currentColor' }))),
        // Drawn on the body, so no surrounding panel can clip it.
        open && ReactDOM.createPortal(
          h('div', { id, role: 'tooltip', className: 'dshac-card', ref: card, style: position ?? { visibility: 'hidden' }, ...hover }, text),
          document.body,
        ),
      )
    }

    function Settings({ form }) {
      const state = React.useSyncExternalStore(
        React.useCallback(listener => form.subscribe(listener), [form]),
        () => form.getSnapshot(),
      )
      // Edits are staged against the revision they started from, so a change made elsewhere is not overwritten.
      const [draft, setDraft] = React.useState(null)
      const [message, setMessage] = React.useState('')
      const [saving, setSaving] = React.useState(false)
      if (state.status !== 'ready') {
        return h('p', { style: muted }, state.status === 'loading' ? 'Loading settings…' : 'Settings are unavailable. Check that the plugin is switched on.')
      }
      const value = state.value ?? {}
      const shown = field => draft?.values[field.key] ?? field.show(value[field.key], value)
      const edit = (field, next) => {
        setMessage('')
        setDraft(current => ({ revision: current?.revision ?? state.revision, values: { ...current?.values, [field.key]: next } }))
      }
      const save = async (event) => {
        event.preventDefault()
        setSaving(true)
        try {
          const changed = { ...draft.values }
          // The address and port are stored apart, so saving either writes both.
          if (changed.publicHost !== undefined || changed.publicPort !== undefined) {
            const typed = changed.publicHost === undefined ? undefined : splitAddress(changed.publicHost).port
            changed.publicHost ??= splitAddress(value.publicHost).name
            changed.publicPort ??= String(typed ?? value.publicPort ?? splitAddress(value.publicHost).port ?? 8443)
          }
          const ops = FIELDS.filter(field => changed[field.key] !== undefined)
            .map(field => ({ op: 'set', path: [field.key], value: field.read(changed[field.key]) }))
          if (await form.mutate(ops, draft.revision)) {
            setDraft(null)
            setMessage('Saved. It applies now.')
          } else {
            setMessage('Not saved. The settings may have changed elsewhere: discard your edits and try again.')
          }
        } catch (error) {
          setMessage('Not saved. ' + (error?.message ?? String(error)))
        }
        setSaving(false)
      }
      const incomplete = !value.allowedLogin || !value.publicHost
      const address = splitAddress(shown(FIELDS[1])).name
      const port = shown(FIELDS[2])
      return h('form', { onSubmit: save, style: { display: 'flex', flexDirection: 'column', gap: 14, maxWidth: 520 } },
        h('style', null, CSS),
        h('h3', { style: { ...text, fontSize: 14, margin: 0 } }, 'Phone access'),
        incomplete && h('p', { style: { ...muted, color: 'var(--dsw-alias-state-warn-primary)' } }, 'The phone cannot connect until the login and the address are both set.'),
        isTailscaleIp(address) && h('p', { style: { ...muted, color: 'var(--dsw-alias-state-warn-primary)' } },
          'With an IP, the phone connects straight to this computer without Serve. Serve must not be using this port: run "tailscale serve --https=' + port + ' off". In the app, enter ' + address + ':' + port + '.'),
        ...FIELDS.map(field => h('div', { key: field.key, style: { display: 'flex', flexDirection: 'column', gap: 4 } },
          h('div', { style: { display: 'flex', alignItems: 'center', gap: 6 } },
            h('label', { htmlFor: 'dshac-' + field.key, style: { ...text, fontWeight: 500 } }, field.label),
            h(InfoTip, { label: field.label, text: field.help }),
          ),
          h('input', {
            id: 'dshac-' + field.key,
            style: input, value: shown(field), spellCheck: false, autoComplete: 'off', disabled: saving || !state.writable && state.writable !== undefined,
            inputMode: field.key === 'maxUploadBytes' || field.key === 'publicPort' ? 'numeric' : 'text',
            onChange: event => edit(field, event.target.value),
          }),
        )),
        h('div', { style: { display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap' } },
          h('button', { type: 'submit', style: button(true, !draft || saving), disabled: !draft || saving }, saving ? 'Saving…' : 'Save'),
          h('button', { type: 'button', style: button(false, !draft || saving), disabled: !draft || saving, onClick: () => { setDraft(null); setMessage('') } }, 'Discard'),
          h('span', { role: 'status', style: muted }, message),
        ),
      )
    }

    return {
      inject: ['slots', 'configForms'],
      apply(ctx) {
        const form = ctx.configForms.get(ENTRY)
        ctx.slots.inject('plugins.bundle.config', () => ctx.slots.register(
          { name: 'plugins.bundle.config', key: PACKAGE },
          () => h(Settings, { form }),
        ))
      },
    }
  },
})
