// The plugin's settings section on DSH's Plugins page. Plain JavaScript: DSH serves this file as it is.
window.__ModuleLoader__.load({
  id: '@local/dsh-android-companion',
  factory: (require) => {
    const React = require('react')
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
        help: 'The Tailscale account your phone is signed in to, usually an email address. Every other account is refused.',
        show: value => value ?? '', read: text => text.trim(),
      },
      {
        key: 'publicHost', label: 'Tailscale Serve address',
        help: 'This computer\'s Tailscale name (desktop.tailnet.ts.net) or its Tailscale IP (100.x.y.z).',
        show: value => splitAddress(value).name,
        read: text => {
          const { name } = splitAddress(text)
          if (/^[\d.]+$/.test(name) && !isTailscaleIp(name)) throw new Error('Use this computer\'s Tailscale IP, which starts with 100.')
          return name
        },
      },
      {
        key: 'publicPort', label: 'Port',
        help: 'With a name: the number after --https= in the serve command. With an IP: the port this plugin listens on.',
        show: (value, all) => String(value ?? splitAddress(all.publicHost).port ?? 8443),
        read: text => {
          const port = Number(text)
          if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('The port must be a whole number from 1 to 65535.')
          return port
        },
      },
      {
        key: 'maxUploadBytes', label: 'Largest upload (MB)',
        help: 'Per photo, video or file, from 1 to 200.',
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
        h('h3', { style: { ...text, fontSize: 14, margin: 0 } }, 'Phone access'),
        incomplete && h('p', { style: { ...muted, color: 'var(--dsw-alias-state-warn-primary)' } }, 'The phone cannot connect until the login and the address are both set.'),
        isTailscaleIp(address) && h('p', { style: { ...muted, color: 'var(--dsw-alias-state-warn-primary)' } },
          'With an IP, the phone connects straight to this computer without Serve. Serve must not be using this port: run "tailscale serve --https=' + port + ' off". In the app, enter ' + address + ':' + port + '.'),
        ...FIELDS.map(field => h('label', { key: field.key, style: { display: 'flex', flexDirection: 'column', gap: 4 } },
          h('span', { style: { ...text, fontWeight: 500 } }, field.label),
          h('input', {
            style: input, value: shown(field), spellCheck: false, autoComplete: 'off', disabled: saving || !state.writable && state.writable !== undefined,
            inputMode: field.key === 'maxUploadBytes' || field.key === 'publicPort' ? 'numeric' : 'text',
            onChange: event => edit(field, event.target.value),
          }),
          h('span', { style: muted }, field.help),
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
