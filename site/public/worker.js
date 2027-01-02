// Runs the engine away from the page, so that the page never waits for a query. The page sends the
// places of the engine's files and the pages to open, and after that one statement at a time. While
// the engine works, this cannot listen, so the page stops it by ending this worker.
'use strict'

let engine

async function open({ runtime, wasm, pages }) {
  if (typeof WebAssembly !== 'object') return postMessage({ failed: 'unsupported' })
  try {
    importScripts(runtime)
    engine = (await TeaVM.wasmGC.load(wasm)).exports
    engine.open(pages ? new Int8Array(pages) : null)
    postMessage({ ready: true })
  } catch (error) {
    // An old browser does not know the kind of WebAssembly that Java needs.
    const old = error instanceof WebAssembly.CompileError || error instanceof WebAssembly.LinkError
    postMessage({ failed: old ? 'unsupported' : 'unreachable' })
  }
}

onmessage = ({ data }) => {
  if (data.open) return open(data.open)
  const text = engine.run(data.sql, data.method)
  // The page keeps the pages of the last change, for the next worker after a Stop.
  const pages = text.startsWith('{"outcome":"changed"') ? engine.pages() : null
  postMessage({ text, pages })
}
