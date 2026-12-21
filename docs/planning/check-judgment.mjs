// 합성 데이터 전용 계약 검사. 모델이나 서비스 DB를 호출하지 않는다.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const read = name => readFileSync(new URL(name, import.meta.url), 'utf8');
const config = JSON.parse(read('rules-v1.draft.json'));
const doc = read('judgment-evidence.md');
const scenarios = JSON.parse(read('judgment-cases.json'));
const levels = ['NONE','MILD','CAUTION','SEVERE'];
const roles = ['employee','customer'];
const text = s => typeof s === 'string' && s.trim().length > 0;
const exact = (v, keys) => v && typeof v === 'object' && !Array.isArray(v) &&
    Object.keys(v).length === keys.split(' ').length && keys.split(' ').every(k => Object.hasOwn(v,k));
const distinct = a => Array.isArray(a) && new Set(a).size === a.length;
const types = Object.keys(config.types);
const tool = 'getJudgmentRules';
const version = config.ruleVersion;

function checkConfig({ruleVersion, types, rules}) {
    assert(text(ruleVersion) && distinct(rules.map(r => r.id)));
    for (const r of rules) {
        assert([r.id, r.when, r.except, r.example].every(text));
        assert(levels.includes(r.level));
        assert(['NONE','MILD'].includes(r.level) ? r.typeId === null : Object.hasOwn(types, r.typeId));
        assert(r.evidenceRefs.length && r.evidenceRefs.every(b => doc.includes('| ' + b + ' ')));
    }
    assert(Object.keys(types).every(t => rules.some(r => r.typeId === t)));
}

function lookup(ids) {
    assert(distinct(ids) && ids.every(id => types.includes(id)));
    return config.rules.filter(r => !r.typeId || ids.includes(r.typeId))
        .map(({evidenceRefs, ...rule}) => rule);
}

// 호출 내역은 서버 실행 기록에서 구성. 모델이 보낸 호출 성공 표시를 신뢰하지 않는다.
function judge(input, attempts, supplements = 0) {
    if (!attempts.length || attempts.length > 2) return 'FAILED';
    for (const [index, {calls, response: out, error}] of attempts.entries()) {
        if (error || !Array.isArray(calls) || (!calls.length && !['READY','NEEDS_INFO'].includes(out?.status))) return 'FAILED';
        if (!calls.length) {
            if (index === 1) return 'FAILED';
            if (attempts.length === 1) return 'RETRY_ONCE';
            continue;
        }
        if (calls.length !== 1 || index !== attempts.length - 1) return 'FAILED';
        const c = calls[0];
        if (c?.ok !== true || c.name !== tool || c.version !== version || input.ruleVersion !== version ||
            !exact(c.args, 'typeIds') || !distinct(c.args.typeIds) ||
            !c.args.typeIds.every(id => types.includes(id))) return 'FAILED';
        const rules = lookup(c.args.typeIds);
        if (out?.status === 'NEEDS_INFO') {
            if (!exact(out,'status reason questions') || !text(out.reason) ||
                !Array.isArray(out.questions) || !out.questions.length || !out.questions.every(text)) return 'FAILED';
            return supplements >= 2 ? 'LIMIT_REACHED' : 'NEEDS_INFO';
        }
        if (!exact(out,'status transcriptVersion ruleVersion findings empathy advice') ||
            out.status !== 'READY' || out.transcriptVersion !== input.transcriptVersion ||
            out.ruleVersion !== version || !text(out.empathy) || !text(out.advice) ||
            !Array.isArray(out.findings)) return 'FAILED';
        const max = {employee:-1, customer:-1};
        for (const f of out.findings) {
            const keys = 'role evidence ruleId level reason' + (f?.level === 'MILD' ? ' impact alternative' : '');
            if (!exact(f, keys) || !roles.includes(f.role) || !text(f.reason) ||
                !rules.some(r => r.id === f.ruleId && r.level === f.level) ||
                !distinct(f.evidence) || !f.evidence.length ||
                !f.evidence.every(id => input.turns.some(t => t.id === id && t.role === f.role &&
                    ['STT','CORRECTED'].includes(t.origin))) ||
                (f.level === 'MILD' && ![f.impact, f.alternative].every(text))) return 'FAILED';
            max[f.role] = Math.max(max[f.role], levels.indexOf(f.level));
        }
        if (Math.min(max.employee,max.customer) < 0) return 'FAILED';
        return max.employee >= 2 ? (max.customer >= 2 ? 'BOTH' : 'EMPLOYEE')
                                 : (max.customer >= 2 ? 'CUSTOMER' : 'NEITHER');
    }
    return 'FAILED';
}

checkConfig(config);
assert.equal(types.length,8);
assert.equal(config.rules.length,19);
assert.equal(new Set(config.rules.flatMap(r => r.evidenceRefs)).size,16);
for (let mask=0; mask<256; mask++) {
    const ids = types.filter((_,i) => mask & (1 << i));
    const rs = lookup(ids);
    assert.deepEqual(new Set(rs.map(r => r.typeId)),new Set([null,...ids]));
    assert(rs.every(r => !('evidenceRefs' in r)));
}
const examples = [...doc.split('### D-3')[1].split('### D-4')[0].matchAll(/```json\n([\s\S]*?)```/g)]
    .map(m => JSON.parse(m[1]));
const [sample,input,args,excerpt,ready,hold] = examples;
for (const r of sample.rules) assert.deepEqual(config.rules.find(x => x.id === r.id), r);
for (const r of excerpt.rules) assert.deepEqual(lookup(args.typeIds).find(x => x.id === r.id), r);
const call = {ok:true,name:tool,version,args};
const ok = {calls:[call],response:ready};
const missed = {calls:[],response:ready};
const pending = {calls:[call],response:hold};
assert.equal(judge(input,[ok]),'CUSTOMER');
assert.equal(judge(input,[pending]),'NEEDS_INFO');

function finding(role,id,ruleId) {
    const {level} = config.rules.find(r => r.id === ruleId);
    const f = {role,ruleId,level,reason:'합성 검사용',evidence:[id]};
    if (level === 'MILD') Object.assign(f,{impact:'불편 가능',alternative:'확인 부탁드려요.'});
    return f;
}
const ranks = ['G1','G2','V1','T1'];
const matrix = [
    ['NEITHER','NEITHER','CUSTOMER','CUSTOMER'],
    ['NEITHER','NEITHER','CUSTOMER','CUSTOMER'],
    ['EMPLOYEE','EMPLOYEE','BOTH','BOTH'],
    ['EMPLOYEE','EMPLOYEE','BOTH','BOTH']
];
for(const [i,e] of ranks.entries()) for(const [j,c] of ranks.entries()) {
    const out = {...ready,findings:[finding('employee','E1',e),finding('customer','C1',c)]};
    assert.equal(judge(input,[{calls:[{...call,args:{typeIds:types}}],response:out}]), matrix[i][j]);
}

// 예상 규칙을 주입해 판정 계산만 검증한다. 모델의 의미 판별 정확도와 구분한다.
for(const {id,turns,expected} of scenarios) {
    const findings = expected.matches.map(([turn,key]) =>
        finding(turns.find(t=>t.id===turn).role,turn,key));
    const ids = [...new Set(findings.map(f=>config.rules.find(r=>r.id===f.ruleId).typeId).filter(Boolean))];
    const response = findings.length ? {...ready,findings} : hold;
    assert.equal(judge({...input,turns},[{calls:[{...call,args:{typeIds:ids}}],response}]),expected.result,id);
}
console.log('OK: 256 조회 조합, 16 등급 조합, 합성 시나리오 ' + scenarios.length + '건, D-3 예시');

const faults = [
    a => a.calls.push(call),
    a => a.calls[0].name = 'other',
    a => a.calls[0].args.typeIds = ['UNKNOWN'],
    a => a.calls[0].args.typeIds = ['PHYSICAL','PHYSICAL'],
    a => a.calls[0].args.text = '허용되지 않는 필드',
    a => a.calls[0].ok = false,
    a => a.calls[0].version = 'old',
    a => a.calls[0].args.typeIds = [],
    a => a.response.findings[2].ruleId = 'UNKNOWN',
    a => a.response.findings[2].level = 'NONE',
    a => a.response.findings[2].evidence = ['X1'],
    a => a.response.findings[2].evidence = ['E1'],
    a => a.response.findings[2].evidence = [],
    a => a.response.findings.splice(1,1),
    a => a.response.findings[0].reason = ' ',
    a => a.response.ruleVersion = 'old',
    a => a.response.transcriptVersion++,
    a => a.response.finalVerdict = 'BOTH',
    a => delete a.response.advice,
    a => a.response = null,
    a => a.response = {...hold, findings:[]},
    a => a.response = {...hold, questions:[]},
    a => a.response.findings[0] = {...a.response.findings[0],ruleId:'G2',level:'MILD'},
    a => a.response.findings[1].alternative = '불필요한 교정',
    a => a.calls = [null],
    a => a.calls[0].ok = 'false',
    a => a.response.findings = [null],
    a => a.response.findings[0].evidence = ['C1','C1']
];
for (const [i,change] of faults.entries()) {
    const a = structuredClone(ok);
    change(a);
    assert.equal(judge(input,[a]),'FAILED','오류 주입 '+(i+1));
}
const paths = [
    [[{calls:[],response:null}], 0, 'FAILED'],
    [[missed], 0, 'RETRY_ONCE'],
    [[missed,ok], 0, 'CUSTOMER'],
    [[missed,missed], 1, 'FAILED'],
    [[missed,missed,ok], 0, 'FAILED'],
    [[{calls:[],error:'timeout'}], 1, 'FAILED'],
    [[pending], 1, 'NEEDS_INFO'],
    [[pending], 2, 'LIMIT_REACHED'],
    [[ok], 2, 'CUSTOMER'],
    [[missed,pending], 2, 'LIMIT_REACHED']
];
for (const [attempts,n,want] of paths) assert.equal(judge(input,attempts,n),want);
const changed = structuredClone(input);
changed.turns[0].origin = 'MANUAL';
assert.equal(judge(changed,[ok]),'FAILED');
changed.turns[0].origin = 'CORRECTED';
assert.equal(judge(changed,[ok]),'CUSTOMER');
const invalidRules = [
    r => r.push(r[0]),
    r => r[0].level='SEVER',
    r => r[1].typeId='NOT_REGISTERED',
    r => r[1].when='',
    r => r[1].evidenceRefs=['B99']
];
for (const edit of invalidRules) {
    const copy = structuredClone(config);
    edit(copy.rules);
    assert.throws(()=>checkConfig(copy));
}
console.log('OK: 오류 주입 '+faults.length+'건, 상태 경로 '+paths.length+'건, 발언 출처 2건, 규칙 오류 '+invalidRules.length+'건');

assert.deepEqual(new Set(scenarios.flatMap(s=>s.expected.matches.map(m=>m[1]))),
    new Set(config.rules.map(r=>r.id)));
assert(distinct(scenarios.map(s=>s.id)));
for (const s of scenarios) {
    const swap = r => r === 'employee' ? 'customer' : 'employee';
    const turns = s.turns.map(t=>({...t,role:swap(t.role)}));
    const findings = s.expected.matches.map(([id,k])=>finding(turns.find(t=>t.id===id).role,id,k));
    const response = findings.length ? {...ready,findings:findings.reverse()} : hold;
    const want = {CUSTOMER:'EMPLOYEE',EMPLOYEE:'CUSTOMER'}[s.expected.result] ?? s.expected.result;
    assert.equal(judge({...input,turns},[{calls:[{...call,args:{typeIds:types}}],response}]),want);
}
console.log('OK: 19개 규칙 포함, 역할·행동 순서 교환 '+scenarios.length+'건');
