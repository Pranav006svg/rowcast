// Where the site stands. It is not at the top of its address but under /rowcast, so nothing may
// begin with a plain slash. Next adds the folder to its own files; this is for all others.

export const ADDRESS = 'https://pranav006svg.github.io/rowcast/'
export const CODE = 'https://github.com/Pranav006svg/rowcast'

export const file = (name: string) => `${process.env.BASE_PATH}/${name}`
/** The number changes with the engine, so a browser never mixes an old one with a new page. */
export const engineFile = (name: string) => `${file(name)}?v=${process.env.ENGINE_VERSION}`
