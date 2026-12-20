const key = 'jinsang.remembered-email.v1'
const normalize = (email) => typeof email === 'string' ? email.trim().toLowerCase() : ''

export function readRememberedEmail(storage) {
  try {
    const store = storage ?? globalThis.localStorage
    return normalize(store.getItem(key))
  } catch {
    return ''
  }
}

export function storeRememberedEmail(enabled, email, storage) {
  try {
    const store = storage ?? globalThis.localStorage
    const address = enabled ? normalize(email) : ''
    if (address && address.length <= 254 && address.includes('@')) store.setItem(key, address)
    else store.removeItem(key)
  } catch {
    // Disabled or full browser storage must not break authentication.
  }
}
