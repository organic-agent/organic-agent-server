// 부하 대본 — 개인 갤러리의 부부가 사진을 보고 고른다. 지금 develop 에 있는 API 만 부른다.
//
//   k6 run -e API=… -e TARGETS=targets.json -e PROFILE=stairs [-e INTENSITY=2] [-e SUMMARY=summary.json] scenario.js
//
// 동작 빈도(RATES)는 운영 로그 일주일에서 잰 분당 호출 수다(초대 갤러리 52번의 부부 한 쌍, 11,664요청). 그때 있던
// 협업 세션 목록(1.07)·알림(1.1)·보정 회차(0.75)는 지금 없는 기능이라 뺐다. 그래서 1× 는 한 사람 분당 9.37회다.
// 부부 한 쌍의 값이라 비율의 대표성은 약하다. 결과를 쓸 때 같이 적는다.
//
// 서명 주소를 만드는 호출: list · detail · watch(셀렉 조회) · 열 때의 셀렉·추천 조회. 폴더 조회는 사진 번호만 준다.
// 요청마다 action(무엇)·stage(그 순간 목표 사용자 수) 태그를 단다.
import http from "k6/http";
import exec from "k6/execution";
import { sleep } from "k6";
import { SharedArray } from "k6/data";
import { textSummary } from "https://jslib.k6.io/k6-summary/0.1.0/index.js";

const API = __ENV.API;
// [{ userId, galleryId, token }]. 가상 사용자마다 따로 읽으면 사람 수 × 파일 크기만큼 메모리를 먹어 한 벌만 둔다.
const TARGETS = new SharedArray("targets", () => JSON.parse(open(__ENV.TARGETS)));
const PROFILE = __ENV.PROFILE || "stairs";
const INTENSITY = Number(__ENV.INTENSITY || 2);
const TICK_SECONDS = 5;
const TICKS_PER_MINUTE = 60 / TICK_SECONDS;
const RATES = {
  list: 4.5,       // 사진 목록 한 페이지
  watch: 2.7,      // 셀렉 상태(photo-selection)
  detail: 0.54,    // 사진 상세
  rating: 1.5,     // 별점
  selection: 0.13, // 담기·빼기 번갈아
};
const PAGE_SIZE = 200;
const MAX_PAGES = 50;

// [올리는 시간, 유지 시간, 목표 사용자 수]
const PROFILES = {
  smoke: [["5s", "40s", 4]],
  stairs: [["30s", "2m", 50], ["30s", "2m", 100], ["30s", "2m", 200], ["30s", "2m", 300], ["30s", "2m", 400]],
  steady: [["30s", "5m", 200]],
  // GC 정지 실험(D0) — 적은 사람으로 10분. 정지는 앱을 띄우고 부하가 7~20분 이어진 뒤에 나타났다.
  soak: [["1m", "9m", 30]],
  // 서버 한계(CAP) — 10명부터 올려 한계가 오는 단계를 찾는다. 회차 하나에 약 25분.
  capacity: [10, 20, 30, 50, 75, 100, 150, 200, 300, 400].map((n) => ["30s", "2m", n]),
};
const STEPS = PROFILES[PROFILE];
if (!STEPS) throw new Error(`알 수 없는 PROFILE: ${PROFILE}`);
const ACTIONS = ["open", "list", "detail", "rating", "select", "deselect", "watch"];

function seconds(text) {
  return text.endsWith("m") ? parseInt(text, 10) * 60 : parseInt(text, 10);
}

// 단계마다 [이름, 시작 초, 끝 초]. 올리는 시간은 다음 단계에 넣는다. report.py 가 서버 지표를 자를 때도 이 값을 쓴다.
const WINDOWS = [];
{
  let at = 0;
  for (const [ramp, hold, target] of STEPS) {
    const start = at;
    at += seconds(ramp) + seconds(hold);
    WINDOWS.push({ stage: String(target), start, hold: start + seconds(ramp), end: at });
  }
}

function stageNow() {
  const elapsed = exec.instance.currentTestRunDuration / 1000;
  for (const w of WINDOWS) if (elapsed < w.end) return w.stage;
  return "down";
}

// 단계 안에서 올리는 중(ramp)인지 유지 중(hold)인지. 판정은 유지 구간만 본다.
function phaseNow() {
  const elapsed = exec.instance.currentTestRunDuration / 1000;
  for (const w of WINDOWS) if (elapsed < w.end) return elapsed < w.hold ? "ramp" : "hold";
  return "down";
}

const stages = [];
for (const [ramp, hold, target] of STEPS) stages.push({ duration: ramp, target }, { duration: hold, target });
stages.push({ duration: "10s", target: 0 });

// 임계값은 판정이 아니라 요약에 단계별·동작별 지표를 만들게 하는 장치다. 판정은 report.py 가 한다.
const thresholds = {};
for (const w of WINDOWS) {
  thresholds[`http_req_duration{stage:${w.stage}}`] = ["p(95)<100000"];
  thresholds[`http_req_duration{stage:${w.stage},action:list}`] = ["p(95)<100000"];
  thresholds[`http_req_failed{stage:${w.stage}}`] = ["rate<=1"];
  // 유지 구간만 — report.py 가 있으면 이쪽으로 판정하고, 요청 수로 처리량을 센다.
  thresholds[`http_req_duration{stage:${w.stage},phase:hold}`] = ["p(95)<100000"];
  thresholds[`http_req_duration{stage:${w.stage},phase:hold,action:list}`] = ["p(95)<100000"];
  thresholds[`http_req_failed{stage:${w.stage},phase:hold}`] = ["rate<=1"];
  thresholds[`http_reqs{stage:${w.stage},phase:hold}`] = ["count>=0"];
}
for (const action of ACTIONS) thresholds[`http_req_duration{action:${action}}`] = ["p(95)<100000"];

export const options = {
  scenarios: { users: { executor: "ramping-vus", startVUs: 0, stages, gracefulRampDown: "10s" } },
  thresholds,
  summaryTrendStats: ["avg", "p(50)", "p(95)", "p(99)", "max"],
};

// 이미 담긴 사진을 담으려는 409 는 정상 응답으로 센다.
const SELECT_STATUSES = http.expectedStatuses({ min: 200, max: 299 }, 409);

// VU 마다 따로 사는 상태
let photoIds = null;
let pageCount = 1;
let nextPage = 0;
let held = null;
// 동작마다 쌓인 몫. 시작값을 흩어 같은 순간에 들어온 사람들이 같은 차례에 몰리지 않게 한다.
const due = Object.fromEntries(Object.keys(RATES).map((action) => [action, Math.random()]));

function me() {
  return TARGETS[(exec.vu.idInTest - 1) % TARGETS.length];
}

function call(method, path, action, body, extra) {
  const params = Object.assign(
    {
      headers: { Authorization: `Bearer ${me().token}`, "Content-Type": "application/json" },
      tags: { action, stage: stageNow(), phase: phaseNow(), name: action },
      timeout: "30s",
    },
    extra || {},
  );
  return http.request(method, `${API}${path}`, body === undefined ? null : JSON.stringify(body), params);
}

function openGallery(g) {
  call("GET", `/api/v1/galleries/${g}`, "open");
  call("GET", `/api/v1/galleries/${g}/members`, "open");
  call("GET", `/api/v1/galleries/${g}/concept-folders`, "open");
  listPhotos(g);
  call("GET", `/api/v1/galleries/${g}/photo-selection`, "open");
  call("GET", `/api/v1/galleries/${g}/photo-selection/recommendations`, "open");
}

function listPhotos(g) {
  const ids = [];
  for (let page = 0; page < MAX_PAGES; page++) {
    const res = call("GET", `/api/v1/galleries/${g}/photos?page=${page}&size=${PAGE_SIZE}`, "list");
    if (res.status !== 200) return;
    const body = res.json();
    for (const photo of body.contents) ids.push(photo.photoId);
    if (!body.hasNext) break;
  }
  if (ids.length > 0) {
    photoIds = ids;
    pageCount = Math.ceil(ids.length / PAGE_SIZE);
  }
}

// 이번 차례에 그 동작을 몇 번 부를지 — 빈도를 쌓아 정수 부분만큼.
function turns(action) {
  due[action] += (RATES[action] * INTENSITY) / TICKS_PER_MINUTE;
  const n = Math.floor(due[action]);
  due[action] -= n;
  return n;
}

function pick() {
  return photoIds[Math.floor(Math.random() * photoIds.length)];
}

export default function () {
  const started = Date.now();
  const g = me().galleryId;

  if (photoIds === null) openGallery(g);

  if (photoIds !== null) {
    for (let i = turns("list"); i > 0; i--) {
      call("GET", `/api/v1/galleries/${g}/photos?page=${nextPage}&size=${PAGE_SIZE}`, "list");
      nextPage = (nextPage + 1) % pageCount;
    }
    for (let i = turns("watch"); i > 0; i--) call("GET", `/api/v1/galleries/${g}/photo-selection`, "watch");
    for (let i = turns("detail"); i > 0; i--) call("GET", `/api/v1/galleries/${g}/photos/${pick()}`, "detail");
    for (let i = turns("rating"); i > 0; i--) {
      call("PUT", `/api/v1/galleries/${g}/photos/${pick()}/rating`, "rating", { score: 1 + Math.floor(Math.random() * 5) });
    }
    for (let i = turns("selection"); i > 0; i--) {
      if (held === null) {
        const id = pick();
        const res = call("POST", `/api/v1/galleries/${g}/photo-selection/photos`, "select",
          { photoIds: [id] }, { responseCallback: SELECT_STATUSES });
        // 내가 담은 것만 뺀다 — 미리 담아 둔 사진이 회차 중에 줄지 않게.
        if (res.status >= 200 && res.status < 300) held = id;
      } else {
        call("DELETE", `/api/v1/galleries/${g}/photo-selection/photos`, "deselect", { photoIds: [held] });
        held = null;
      }
    }
  }

  sleep(Math.max(0, TICK_SECONDS - (Date.now() - started) / 1000));
}

export function handleSummary(data) {
  return {
    [__ENV.SUMMARY || "summary.json"]: JSON.stringify(Object.assign(
      { windows: WINDOWS, profile: PROFILE, intensity: INTENSITY, ratePerUser: Object.values(RATES).reduce((a, b) => a + b, 0) },
      data,
    )),
    stdout: textSummary(data, { indent: " ", enableColors: false }),
  };
}
