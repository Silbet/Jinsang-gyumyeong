const catalog = {
  'v2:A01': { type: '보상·특혜 압박', name: '나만예외 대왕', sheet: 'o', box: '5 6 302 302' },
  'v2:A02': { type: '보상·특혜 압박', name: '덤까지 요정', sheet: 'o', box: '309 5 315 307' },
  'v2:A03': { type: '보상·특혜 압박', name: '규정 지우개', sheet: 'o', box: '631 4 294 307' },
  'v2:A04': { type: '보상·특혜 압박', name: '당장 알람', sheet: 'o', box: '929 6 320 302' },
  'v2:A05': { type: '보상·특혜 압박', name: '보상 뻥튀기 복어', sheet: 'n', box: '279 25 270 247' },
  'v2:A06': { type: '보상·특혜 압박', name: '별점 흥정 저울', sheet: 'n', box: '566 21 270 253' },
  'v2:A07': { type: '보상·특혜 압박', name: '인맥 만능키', sheet: 'n', box: '858 15 240 261' },
  'v2:A08': { type: '보상·특혜 압박', name: '보상 복사기', sheet: 'n', box: '1108 27 288 248' },
  'v2:B01': { type: '폭언·모욕', name: '돌려까기 꽈배기', sheet: 'n', box: '23 12 249 265' },
  'v2:B02': { type: '폭언·모욕', name: '말가시 고슴이', sheet: 'o', box: '1 628 302 301' },
  'v2:B03': { type: '폭언·모욕', name: '망신 확성기', sheet: 'o', box: '604 628 318 301' },
  'v2:B04': { type: '폭언·모욕', name: '깔보는 황제펭귄', sheet: 'o', box: '925 627 318 301' },
  'v2:B05': { type: '폭언·모욕', name: '막말 수도꼭지', sheet: 'n', box: '10 296 267 253' },
  'v2:B06': { type: '폭언·모욕', name: '조롱 녹음기', sheet: 'n', box: '283 300 268 247' },
  'v2:B07': { type: '폭언·모욕', name: '싸잡기 그물', sheet: 'n', box: '553 296 268 254' },
  'v2:B08': { type: '폭언·모욕', name: '사과 강요 심판', sheet: 'o', box: '607 940 318 309' },
  'v2:C01': { type: '반복 요구·운영 방해', name: '도돌이 앵무', sheet: 'o', box: '4 319 302 301' },
  'v2:C02': { type: '반복 요구·운영 방해', name: '무한재생 DJ', sheet: 'o', box: '310 319 316 301' },
  'v2:C03': { type: '반복 요구·운영 방해', name: '말끊기 가위', sheet: 'o', box: '632 319 295 301' },
  'v2:C04': { type: '반복 요구·운영 방해', name: '책임 핑퐁왕', sheet: 'o', box: '930 940 314 309' },
  'v2:C05': { type: '반복 요구·운영 방해', name: '호출벨 딱따구리', sheet: 'n', box: '824 300 264 252' },
  'v2:C06': { type: '반복 요구·운영 방해', name: '조건 눈덩이', sheet: 'n', box: '1099 309 300 240' },
  'v2:C07': { type: '반복 요구·운영 방해', name: '마감 찰떡', sheet: 'n', box: '5 580 266 246' },
  'v2:C08': { type: '반복 요구·운영 방해', name: '번복 스위치', sheet: 'n', box: '278 578 259 245' },
  'v2:D01': { type: '수칙 위반·타인 방해', name: '새치기 캥거루', sheet: 'n', box: '544 561 258 270' },
  'v2:D02': { type: '수칙 위반·타인 방해', name: '자리찜 문어', sheet: 'n', box: '809 582 296 245' },
  'v2:D03': { type: '수칙 위반·타인 방해', name: '길막 바리케이드', sheet: 'n', box: '1106 577 294 247' },
  'v2:D04': { type: '수칙 위반·타인 방해', name: '볼륨 만렙 스피커', sheet: 'n', box: '5 850 260 263' },
  'v2:D05': { type: '수칙 위반·타인 방해', name: '무단 찰칵 카메라', sheet: 'n', box: '270 848 280 265' },
  'v2:D06': { type: '수칙 위반·타인 방해', name: '선 넘는 운동화', sheet: 'n', box: '552 866 269 236' },
  'v2:D07': { type: '수칙 위반·타인 방해', name: '어디서나 도시락', sheet: 'n', box: '827 850 267 260' },
  'v2:D08': { type: '수칙 위반·타인 방해', name: '뒤처리 탈주컵', sheet: 'n', box: '1095 886 305 229' },
}

export function nicknames({ status, result, transcript }) {
  const badges = new Map()
  if (status !== 'COMPLETED' || !result?.findings || !transcript?.turns ||
      !['A', 'B'].includes(transcript.employeeSpeaker) ||
      [result.employeeLevel, result.customerLevel].includes('SEVERE') ||
      result.findings.some(f => f.level === 'SEVERE' ||
        ['성희롱·성적 접촉', '신체 위협·폭력'].includes(f.type))) return badges
  const used = new Set()
  const turns = new Map(transcript.turns.map(t => [t.turnId, t]))
  result.findings.forEach((f, i) => {
    if (!Object.hasOwn(catalog, f.nicknameCode) || used.has(f.role) ||
        !['EMPLOYEE', 'CUSTOMER'].includes(f.role)) return
    const card = catalog[f.nicknameCode]
    const staff = f.role === 'EMPLOYEE'
    if (card.type !== f.type || f.level !== 'CAUTION' ||
        (staff ? result.employeeLevel : result.customerLevel) !== 'CAUTION') return
    if (!f.evidenceIds?.length || !f.evidenceIds.every(id => {
      const t = turns.get(id)
      return t?.redactedText?.trim() && ['A', 'B'].includes(t.speaker) &&
        (t.speaker === transcript.employeeSpeaker) === staff
    })) return
    badges.set(i, card)
    used.add(f.role)
  })
  return badges
}
