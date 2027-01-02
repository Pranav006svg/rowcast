// The engine as the page sees it: it gives answers, and it can always be stopped.
//
// A query that runs forever keeps the worker busy, and a busy worker hears nothing. So Stop ends
// the worker and starts another one with the pages as they were after the last change. That is why
// the page keeps a copy of them. The engine stops most queries by itself before that (Limits.java).

import type { Method, Problem, RunFile, Table } from './run.ts'

/** Unsupported: this browser cannot run it. Unreachable: its files did not arrive. */
export type Status = 'loading' | 'ready' | 'running' | 'unsupported' | 'unreachable'
export type Answer = RunFile | Problem

interface Order { sql: string; method: Method | null; answered: (answer: Answer) => void }
interface Files { worker: string; runtime: string; wasm: string }
type Told = { ready: true } | { failed: 'unsupported' | 'unreachable' } | { text: string; pages: Int8Array | null }

/** The engine gives up after 5 seconds. If it does not even do that, the page ends it. */
const PATIENCE = 10_000

export class Engine {
  private worker: Worker | null = null
  private pages: Int8Array | null = null
  private tables: Table[] = []
  private order: Order | null = null
  private timer: ReturnType<typeof setTimeout> | undefined
  private status: Status = 'loading'
  private readonly files: Files
  private readonly changed: (status: Status) => void

  constructor(files: Files, changed: (status: Status) => void) {
    this.files = files
    this.changed = changed
    this.start()
  }

  /** Runs one statement, as soon as the engine is there. A statement before it is given up. */
  run(sql: string, method: Method | null): Promise<Answer> {
    if (this.status === 'running') this.stop('Stopped, because another statement was started. Nothing was changed.')
    return new Promise((answered) => {
      this.order = { sql, method, answered }
      if (this.status === 'ready') this.send()
    })
  }

  get busy() {
    return this.status === 'running'
  }

  stop(message = 'Stopped. Nothing was changed.') {
    if (this.status === 'running') this.giveUp('halted', message)
  }

  /** Back to a fresh library. */
  reset() {
    this.pages = null
    this.order = null
    this.start()
  }

  close() {
    clearTimeout(this.timer)
    this.worker?.terminate()
    this.worker = null
  }

  private start() {
    this.close()
    this.tell('loading')
    try {
      const worker = new Worker(this.files.worker)
      this.worker = worker
      worker.onmessage = ({ data }: MessageEvent<Told>) => this.hear(data)
      worker.onerror = (event) => {
        event.preventDefault()
        if (this.status === 'loading') this.tell('unreachable')
        else this.giveUp('broken', `Something inside Rowcast broke. That is a mistake in the engine, not in your SQL. It said: ${event.message}`)
      }
      // A copy goes to the worker and the page keeps its own.
      worker.postMessage({ open: { runtime: this.files.runtime, wasm: this.files.wasm, pages: this.pages } })
    } catch {
      this.tell('unsupported')
    }
  }

  private hear(told: Told) {
    if ('failed' in told) {
      this.close()
      return this.tell(told.failed)
    }
    if ('ready' in told) {
      this.tell('ready')
      if (this.order) this.send()
      return
    }
    clearTimeout(this.timer)
    if (told.pages) this.pages = told.pages
    const answer = JSON.parse(told.text) as Answer
    this.tables = answer.tables
    this.finish(answer)
  }

  private send() {
    if (!this.order) return
    this.tell('running')
    this.timer = setTimeout(() => this.giveUp('halted', 'Stopped, because the engine did not answer for 10 seconds. Nothing was changed.'), PATIENCE)
    this.worker?.postMessage({ sql: this.order.sql, method: this.order.method })
  }

  private finish(answer: Answer) {
    const order = this.order
    this.order = null
    this.tell('ready')
    order?.answered(answer)
  }

  private giveUp(outcome: Problem['outcome'], message: string) {
    const order = this.order
    this.order = null
    this.start()
    order?.answered({ outcome, message, tables: this.tables })
  }

  private tell(status: Status) {
    this.status = status
    this.changed(status)
  }
}
