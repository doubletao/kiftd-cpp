// Natural sort comparator, mirrors the "NATURAL" collation registered in
// src/database.cpp so the client-side order (play list / PDF chapters) always
// matches the server-side directory order.
// xxx1 < xxx2 < ... < xxx10, and zero-padded names like xxx01 keep working.

function isDigit(code: number): boolean {
  return code >= 0x30 && code <= 0x39
}

// Compare equal-length code-unit runs of the same string slices
function cmpRun(x: string, xi: number, y: string, yi: number, len: number): number {
  for (let k = 0; k < len; k++) {
    const a = x.charCodeAt(xi + k)
    const b = y.charCodeAt(yi + k)
    if (a !== b) return a < b ? -1 : 1
  }
  return 0
}

export function naturalCompare(x: string, y: string): number {
  let i = 0
  let j = 0
  while (i < x.length && j < y.length) {
    const da = isDigit(x.charCodeAt(i))
    const db = isDigit(y.charCodeAt(j))
    if (da && db) {
      const ai = i
      const bi = j
      while (i < x.length && isDigit(x.charCodeAt(i))) i++
      while (j < y.length && isDigit(y.charCodeAt(j))) j++
      // Strip leading zeros, compare by significant digits (no int conversion,
      // so arbitrarily long digit runs are safe)
      let asi = ai
      let bsi = bi
      while (asi < i && x.charCodeAt(asi) === 0x30) asi++
      while (bsi < j && y.charCodeAt(bsi) === 0x30) bsi++
      const alen = i - asi
      const blen = j - bsi
      if (alen !== blen) return alen < blen ? -1 : 1
      if (alen > 0) {
        const c = cmpRun(x, asi, y, bsi, alen)
        if (c !== 0) return c
      }
      // Same numeric value -> order by the raw digit text ("01" < "1"),
      // keeping the comparison deterministic and a total order
      const ao = i - ai
      const bo = j - bi
      const olen = Math.min(ao, bo)
      if (olen > 0) {
        const c = cmpRun(x, ai, y, bi, olen)
        if (c !== 0) return c
      }
      if (ao !== bo) return ao < bo ? -1 : 1
    } else if (da !== db) {
      // Digit runs sort before non-digit characters
      return da ? -1 : 1
    } else {
      const ca = x.charCodeAt(i)
      const cb = y.charCodeAt(j)
      if (ca !== cb) return ca < cb ? -1 : 1
      i++
      j++
    }
  }
  if (i === x.length && j === y.length) return 0
  return i === x.length ? -1 : 1
}
