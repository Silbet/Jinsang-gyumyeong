export async function recordJob(api, path, body, signal, wait = ms => new Promise(resolve => setTimeout(resolve, ms))) {
  let receipt = await api(path + '/jobs', { method: 'POST', body })
  const jobId = receipt?.jobId
  if (!/^[0-9a-f-]{36}$/.test(jobId)) throw Error('Invalid job')
  for (let n = 0; n < 1000; ++n) {
    if (receipt.jobId !== jobId || '/' + receipt.recordId !== path) throw Error('Wrong job')
    if (receipt.status === 'DONE') return receipt
    if (receipt.status !== 'PENDING') throw Object.assign(Error('Job failed'), { code: receipt.code })
    await wait(n < 4 ? 500 : 2000)
    signal.throwIfAborted()
    try {
      receipt = await api(path + '/jobs/' + jobId)
    } catch (error) {
      // A missing receipt still permits recovery through the record detail endpoint.
      if (error.status === 404) throw new Error('Job receipt expired', { cause: error })
      throw error
    }
  }
  throw Error('Job timeout')
}
