import React, { useEffect, useState } from 'react'
import { createRoot } from 'react-dom/client'
import './styles.css'

const scenarios = {
  GREENFIELD: 'Build a URL shortener that creates unique short URLs, redirects users to their original URLs, and tracks redirect counts.',
  BROWNFIELD: 'Enhance the existing URL shortener to support expiration dates and prevent expired URLs from being redirected.',
  AMBIGUOUS: 'Make the URL shortener more reliable and improve its analytics.',
}
const name = value => value.toLowerCase().replaceAll('_', ' ')
const when = value => value ? new Date(value).toLocaleString() : '—'

function App() {
  const [token, setToken] = useState('')
  const [credential, setCredential] = useState('')
  const [tab, setTab] = useState('workflows')
  const [scenario, setScenario] = useState('GREENFIELD')
  const [requirement, setRequirement] = useState(scenarios.GREENFIELD)
  const [mode, setMode] = useState('DETERMINISTIC')
  const [injectFailure, setInject] = useState(false)
  const [list, setList] = useState([])
  const [metrics, setMetrics] = useState(null)
  const [id, setId] = useState('')
  const [detail, setDetail] = useState(null)
  const [audit, setAudit] = useState([])
  const [selection, setSelection] = useState('')
  const [artifacts, setArtifacts] = useState([])
  const [notice, setNotice] = useState('')

  async function api(path, body) {
    const response = await fetch(path, {
      method: body === undefined ? 'GET' : 'POST',
      headers: { Authorization: 'Bearer ' + token, ...(body === undefined ? {} : { 'Content-Type': 'application/json' }) },
      ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    })
    if (!response.ok) {
      const error = await response.json().catch(() => ({}))
      throw new Error(error.detail || error.title || 'Request failed (' + response.status + ')')
    }
    return response.status === 204 || response.status === 202 ? null : response.json()
  }

  useEffect(() => {
    if (!token || tab !== 'workflows') return
    let active = true
    async function refresh() {
      try {
        const [workflows, stats, current, events, versions] = await Promise.all([
          api('/api/workflows'), api('/api/workflows/metrics'),
          id ? api('/api/workflows/' + id) : null,
          id ? api('/api/workflows/' + id + '/audit') : [],
          id && selection ? api('/api/workflows/' + id + '/artifacts/' + selection) : [],
        ])
        if (!active) return
        setList(workflows)
        setMetrics(stats)
        setDetail(current)
        setAudit(events)
        setArtifacts(versions)
      } catch (error) { if (active) setNotice(error.message) }
    }
    refresh()
    const timer = setInterval(refresh, 1500)
    return () => { active = false; clearInterval(timer) }
  }, [token, tab, id, selection])

  async function action(run) {
    setNotice('')
    try { await run() } catch (error) { setNotice(error.message) }
  }

  function selectWorkflow(workflowId) {
    setDetail(null)
    setSelection('')
    setArtifacts([])
    setId(workflowId)
  }

  return <>
    <header className="bar"><div className="shell top">
      <div className="brand"><span aria-hidden="true">↳</span> Engineering workspace</div>
      <nav aria-label="Main navigation">
        <button className={tab === 'workflows' ? 'selected' : ''} onClick={() => setTab('workflows')}>Workflows</button>
        <button className={tab === 'links' ? 'selected' : ''} onClick={() => setTab('links')}>URL shortener</button>
      </nav>
      <form className="auth" onSubmit={event => {
        event.preventDefault(); setToken(credential.trim()); setCredential(''); setNotice('')
      }}>
        <input type="password" aria-label="Access token" placeholder={token ? 'Switch identity' : 'Paste access token'} value={credential}
          onChange={event => setCredential(event.target.value)} required />
        <button type="submit">Connect</button>
      </form>
    </div></header>
    <main className="shell">
      {notice && <p className="notice" role="alert">{notice}</p>}
      {tab === 'links' ? <Shortener api={api} action={action} /> : <>
        <div className="heading"><h1>Workflows</h1><p>Review requirements, changes, build evidence, and release decisions.</p></div>
        {metrics && <div className="metrics">{[
          ['Active', metrics.active], ['Completed', metrics.completed], ['Awaiting review', metrics.approvals_waiting],
          ['Success rate', metrics.success_percent == null ? '—' : metrics.success_percent + '%'],
          ['Retries', metrics.retries], ['Rollbacks', metrics.rollbacks],
          ['Mean recovery', metrics.mean_recovery_seconds == null ? '—' : Number(metrics.mean_recovery_seconds).toFixed(1) + ' s'],
        ].map(([label, value]) => <div key={label}><span>{label}</span><strong>{value}</strong></div>)}</div>}
        <div className="columns"><aside>
          <section><h2>New workflow</h2>
            <form onSubmit={event => {
              event.preventDefault()
              action(async () => selectWorkflow((await api('/api/workflows', { scenario, mode, requirement, injectFailure })).id))
            }}>
              <label>Scenario<select value={scenario} onChange={event => {
                setScenario(event.target.value); setRequirement(scenarios[event.target.value])
              }}>{Object.keys(scenarios).map(s => <option key={s} value={s}>{name(s)}</option>)}</select></label>
              <label>Execution mode<select value={mode} onChange={event => setMode(event.target.value)}>
                <option value="DETERMINISTIC">Deterministic</option><option value="LIVE">Live Codex</option>
              </select></label>
              <label>Requirement<textarea required maxLength={4000} value={requirement}
                onChange={event => setRequirement(event.target.value)} rows={5} /></label>
              <label className="check"><input type="checkbox" checked={injectFailure}
                onChange={event => setInject(event.target.checked)} /> Inject one transient build failure</label>
              <button className="primary" disabled={!token}>Submit requirement</button>
            </form></section>
          <section><h2>Recent workflows</h2><div className="workflow-list">{list.map(item =>
            <button key={item.id} className={item.id === id ? 'current' : ''} onClick={() => selectWorkflow(item.id)}>
              <strong>{name(item.scenario)}</strong><span>{name(item.status)} · {item.id.slice(0, 8)}</span>
            </button>
          )}{!list.length && <p className="muted">{token ? 'No workflows yet.' : 'Connect to see workflows.'}</p>}</div></section>
        </aside>
        <div className="content">
          {detail ? <>
            <section><div className="title-row"><h2>{name(detail.workflow.scenario)} workflow</h2>
              <span className={'state ' + detail.workflow.status}>{name(detail.workflow.status)}</span></div>
              <p>{detail.workflow.requirement}</p>
              <p className="muted">{detail.workflow.id} · {name(detail.workflow.mode)}</p>
              <h3>Dependency graph</h3>
              <Graph tasks={detail.tasks} dependencies={detail.dependencies} onSelect={step => {
                setArtifacts([]); setSelection(step)
              }} />
            </section>
            {selection && <TaskPanel key={id + selection} selected={selection} task={detail.tasks.find(t => t.kind === selection)}
              artifacts={artifacts} id={id} api={api} action={action} />}
            <section><h2>Workflow actions</h2>
              <form className="actions" onSubmit={event => {
                event.preventDefault()
                const fields = new FormData(event.currentTarget)
                action(() => api('/api/workflows/' + id + '/revisions', Object.fromEntries(fields)))
              }}>
                <label>Revise upstream artifact<select name="upstream">
                  <option value="ANALYZE">Requirement</option><option value="ARCHITECTURE">Architecture</option>
                  <option value="IMPACT">Impact analysis</option>
                </select></label>
                <label>Revised text<textarea name="text" required /></label>
                <label>Reason<input name="reason" required /></label>
                <button>Submit revision</button>
              </form>
              <button className="danger" onClick={() => {
                if (window.confirm('Stop this workflow and restore its checkpoint?')) action(() => api('/api/workflows/' + id + '/cancel', {}))
              }}>Cancel workflow</button>
            </section>
            <section><h2>Audit history</h2><ol className="events">{[...audit].reverse().map(event =>
              <li key={event.id}><strong>{name(event.event)}</strong> {event.kind && '· ' + name(event.kind)}
                <small>{when(event.occurred_at)} · {event.actor}</small><p>{event.detail}</p></li>)}</ol></section>
          </> : <section className="empty"><h2>Select a workflow</h2><p>Its graph, artifacts, and audit history will appear here.</p></section>}
        </div></div>
      </>}
    </main>
  </>
}

function Graph({ tasks, dependencies, onSelect }) {
  const levels = {}
  tasks.forEach(task => {
    const incoming = dependencies.filter(edge => edge.task_kind === task.kind)
    levels[task.kind] = Math.max(-1, ...incoming.map(edge => levels[edge.upstream_kind] ?? 0)) + 1
  })
  const groups = Object.groupBy(tasks, task => levels[task.kind])
  return <div className="graph" aria-label="Workflow dependency graph">{Object.entries(groups).map(([level, group]) =>
    <div className="lane" key={level}>{group.map(task => <button key={task.kind} className="node" onClick={() => onSelect(task.kind)}>
      <strong>{name(task.kind)}</strong><span className={'state ' + task.state}>{name(task.state)}</span>
      <small>v{task.version} · {task.attempts} attempts</small>
      <small>{dependencies.filter(edge => edge.task_kind === task.kind).map(edge => name(edge.upstream_kind)).join(' + ') || 'Entry'}</small>
    </button>)}</div>)}</div>
}

function TaskPanel({ selected, task, artifacts, id, api, action }) {
  const current = artifacts.find(artifact => artifact.version === task?.version)
  const gate = selected === 'CHANGE_REVIEW' || selected === 'RELEASE_REVIEW'
  const pending = task?.state === 'WAITING'
  return <section><h2>{name(selected)}</h2>
    <p className="muted">Started {when(task?.started_at)} · Ended {when(task?.ended_at)}</p>
    {task?.failure && <p className="notice">{task.failure}</p>}
    {[...artifacts].reverse().map(artifact => <details key={artifact.version} open={artifact.version === task?.version}>
      <summary>Version {artifact.version} · {artifact.sha256.slice(0, 12)}</summary><pre>{artifact.content}</pre>
    </details>)}
    {pending && gate && current && <form onSubmit={event => {
      event.preventDefault()
      const fields = new FormData(event.currentTarget)
      action(() => api('/api/workflows/' + id + '/tasks/' + selected + '/approval', {
        version: current.version, hash: current.sha256,
        baseline: current.content.split('\n')[0].slice('Baseline: '.length),
        approved: event.nativeEvent.submitter.value === 'approve', reason: fields.get('reason'),
      }))
    }}>
      <label>Review reason<textarea name="reason" required maxLength={600} /></label>
      <div className="row"><button className="primary" value="approve">Approve this version</button>
        <button className="danger" value="reject">Reject</button></div>
    </form>}
    {pending && selected === 'CLARIFY' && <form onSubmit={event => {
      event.preventDefault()
      const fields = new FormData(event.currentTarget)
      action(() => api('/api/workflows/' + id + '/clarifications', { answer: fields.get('answer') }))
    }}><label>Clarification<textarea name="answer" required /></label><button className="primary">Send answer</button></form>}
  </section>
}

function Shortener({ api, action }) {
  const [link, setLink] = useState(null)
  const [analytics, setAnalytics] = useState(null)
  return <><div className="heading"><h1>URL shortener</h1><p>Create an HTTP or HTTPS link and inspect its redirect count.</p></div>
    <div className="link-grid"><section><h2>Create a link</h2><form onSubmit={event => {
      event.preventDefault()
      const fields = new FormData(event.currentTarget)
      action(async () => {
        setAnalytics(null)
        setLink(await api('/api/urls', { destination: fields.get('destination'), alias: fields.get('alias') || null,
          expiresAt: fields.get('expiresAt') ? new Date(fields.get('expiresAt')).toISOString() : null }))
      })
    }}>
      <label>Destination<input type="url" name="destination" required placeholder="https://example.com" /></label>
      <label>Custom alias <small>optional</small><input name="alias" minLength={4} maxLength={32} pattern="[A-Za-z0-9_\\-]+" /></label>
      <label>Expiration <small>optional</small><input name="expiresAt" type="datetime-local" /></label>
      <button className="primary">Create short URL</button>
    </form></section><section><h2>Result</h2>
      {link ? <><p><a href={link.shortUrl} target="_blank" rel="noreferrer">{link.shortUrl}</a></p>
        <div className="row"><button onClick={() => action(() => navigator.clipboard.writeText(link.shortUrl))}>Copy</button>
          <button onClick={() => action(async () => setAnalytics(await api('/api/urls/' + link.code + '/analytics')))}>Refresh analytics</button></div>
        {analytics && <dl><dt>Redirects</dt><dd>{analytics.redirectCount}</dd><dt>Created</dt><dd>{when(analytics.createdAt)}</dd>
          <dt>Last accessed</dt><dd>{when(analytics.lastAccessedAt)}</dd><dt>Expires</dt><dd>{when(analytics.expiresAt)}</dd></dl>}</>
        : <p className="muted">Create a link to see its result.</p>}
    </section></div></>
}

createRoot(document.getElementById('root')).render(<App />)
