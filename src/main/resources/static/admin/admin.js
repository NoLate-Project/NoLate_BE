"use strict";
const byId = id => document.getElementById(id);
const number = value => value.toLocaleString("ko-KR");
const timestamp = value => new Date(value).toLocaleString("ko-KR", {
  timeZone: "Asia/Seoul", month: "numeric", day: "numeric", hour: "2-digit", minute: "2-digit"
});
const methods = { COMMON: "이메일", APPLE: "Apple", GOOGLE: "Google", KAKAO: "카카오", NAVER: "네이버" };
const sum = (rows, key) => rows.reduce((total, row) => total + row[key], 0);
let session, busy = false, cursor, days = 7, inbox = false;

function node(tag, text) {
  const el = document.createElement(tag);
  if (text != null) el.textContent = text;
  return el;
}

async function api(url, body) {
  const headers = { "Content-Type": "application/json" };
  if (session) headers.Authorization = "Bearer " + session.accessToken;
  const response = await fetch(url, {
    headers, method: body ? "POST" : "GET", body: JSON.stringify(body), cache: "no-store",
    signal: AbortSignal.timeout(15000)
  });
  if (response.status === 401 && session) {
    reset();
    throw Error("로그인이 만료되었습니다. 다시 로그인하세요.");
  }
  if (response.status === 403) {
    reset();
    throw Error("운영 권한이 없는 계정입니다.");
  }
  const result = await response.json();
  if (!response.ok || !result.success) throw Error(result.errorMessage || "요청을 처리하지 못했습니다.");
  return result.data;
}

function reset() {
  session = null;
  hideTip();
  byId("series").onchange = null;
  dailyValues = [];
  for (const key of ["aria-valuetext", "aria-valuenow", "aria-valuemax", "aria-label"]) plot.removeAttribute(key);
  byId("login").hidden = false;
  byId("dashboard").hidden = true;
  byId("credentials").reset();
  for (const id of ["totals", "saved", "recent", "chart", "accounts", "requests", "api-count", "series", "tickets", "badge", "chart-label", "sync", "range"]) {
    byId(id).replaceChildren();
  }
  byId("daily").querySelector("div").replaceChildren();
  byId("filter").value = "true";
  byId("username").focus();
}

async function run(action, errorBox = byId("error")) {
  if (busy) return;
  busy = true;
  const focused = document.activeElement;
  const controls = document.querySelectorAll("button,input,select,textarea");
  controls.forEach(el => el.disabled = true);
  errorBox.textContent = byId("error").textContent = byId("feedback").textContent = "";
  const timer = setTimeout(() => {
    const mark = node("img");
    mark.width = mark.height = 32;
    mark.src = "/admin/mark.png";
    mark.alt = "";
    byId("feedback").append(mark, "처리 중입니다.");
  }, 300);
  try {
    await action();
  } catch (error) {
    const box = session && errorBox.isConnected ? errorBox : byId("error");
    box.textContent = error instanceof TypeError || error instanceof DOMException || error instanceof SyntaxError
      ? "연결을 확인하고 다시 시도하세요." : error.message;
    box.scrollIntoView({ block: "nearest" });
  } finally {
    clearTimeout(timer);
    byId("feedback").replaceChildren();
    controls.forEach(el => el.disabled = false);
    busy = false;
    if (document.activeElement === document.body && focused?.isConnected) focused.focus({ preventScroll: true });
  }
}

function table(parent, headings, rows, empty) {
  if (!rows.length) return parent.replaceChildren(node("p", empty));
  const el = node("table");
  const head = el.createTHead().insertRow();
  for (const title of headings) {
    const th = node("th", title);
    th.scope = "col";
    head.append(th);
  }
  const body = el.createTBody();
  for (const [label, ...values] of rows) {
    const row = body.insertRow();
    const th = node("th");
    th.append(label);
    th.scope = "row";
    row.append(th);
    for (const value of values) row.insertCell().textContent = typeof value === "number" ? number(value) : value;
  }
  parent.replaceChildren(el);
}

const plot = byId("chart");
const tip = byId("tip");
const series = byId("series");
let dailyValues = [];
let activeDay = 0;

function hideTip() {
  tip.hidden = true;
  tip.replaceChildren();
  plot.querySelector(".active")?.classList.remove("active");
  plot.removeAttribute("aria-describedby");
}

function showDay(index, reveal = true) {
  if (!dailyValues.length) return;
  activeDay = Math.max(0, Math.min(index, dailyValues.length - 1));
  const { day, calls, failures, rows } = dailyValues[activeDay];
  const summary = number(calls) + "건 · 오류 " + number(failures) + "건";
  plot.setAttribute("aria-valuenow", activeDay + 1);
  plot.setAttribute("aria-valuetext", day + " · " + summary);
  if (!reveal) return;
  const column = plot.children[activeDay];
  if (column.classList.contains("active")) return;
  hideTip();
  column.classList.add("active");
  const header = node("strong", day);
  const counts = node("div", summary);
  tip.append(header, counts);
  if (rows.length === 1) tip.append(node("div", rows[0].label || rows[0].endpoint));
  const breakdown = rows.length > 1 ? rows.slice(0, 3) : [];
  for (const row of breakdown) {
    const entry = node("div");
    entry.append(node("span", row.label || row.endpoint), node("b", number(row.calls) + "건"));
    tip.append(entry);
  }
  if (rows.length > 3) {
    const rest = node("div");
    rest.append(node("span", "그 외 " + (rows.length - 3) + "개 API"), node("b", number(sum(rows.slice(3), "calls")) + "건"));
    tip.append(rest);
  }
  tip.hidden = false;
  plot.setAttribute("aria-describedby", "tip");
  const center = column.offsetLeft + column.offsetWidth / 2;
  const bar = column.querySelector("i");
  const gap = bar.offsetWidth / 2 + 12;
  const maxLeft = plot.clientWidth - tip.offsetWidth;
  const beside = center + gap <= maxLeft ? center + gap : center - gap - tip.offsetWidth;
  const left = beside >= 0 ? beside : Math.max(0, Math.min(center - tip.offsetWidth / 2, maxLeft));
  tip.style.left = left + "px";
  const above = beside >= 0 ? Math.min(bar.offsetTop, plot.offsetHeight - tip.offsetHeight - 32)
    : bar.offsetTop - tip.offsetHeight - 8;
  // Keep the card visible if the chart was scrolled to the top of the viewport.
  const box = plot.getBoundingClientRect();
  const scale = box.height / plot.offsetHeight;
  tip.style.top = Math.max(above, (8 - box.top) / scale) + "px";
}

function inspectPointer(event) {
  const box = plot.getBoundingClientRect();
  showDay(Math.floor((event.clientX - box.left) / box.width * dailyValues.length));
}

plot.onpointerdown = event => {
  if (event.pointerType !== "mouse") plot.setPointerCapture(event.pointerId);
  inspectPointer(event);
};
plot.onpointermove = event => {
  if (event.pointerType === "mouse" || event.buttons) inspectPointer(event);
};
plot.onpointerleave = event => { if (event.pointerType === "mouse") hideTip(); };
plot.onpointercancel = hideTip;
plot.onfocus = () => showDay(activeDay);
plot.onblur = hideTip;
plot.onkeydown = event => {
  if (event.key === "Escape") return hideTip();
  const keys = { ArrowLeft: activeDay - 1, ArrowDown: activeDay - 1,
    ArrowRight: activeDay + 1, ArrowUp: activeDay + 1, Home: 0, End: dailyValues.length - 1 };
  if (Object.hasOwn(keys, event.key)) {
    event.preventDefault();
    showDay(keys[event.key]);
  }
};
document.addEventListener("pointerdown", event => { if (!plot.contains(event.target)) hideTip(); });
document.addEventListener("keydown", event => { if (event.key === "Escape") hideTip(); });
window.addEventListener("resize", hideTip);

function chart(data, rows) {
  hideTip();
  const label = series.selectedOptions[0].textContent;
  dailyValues = [];
  const date = new Date(data.from);
  while (date.toISOString().slice(0, 10) <= data.through) {
    const day = date.toISOString().slice(0, 10);
    const entries = rows.filter(row => row.day === day).sort((a,b) => b.calls - a.calls);
    dailyValues.push({ day, calls: sum(entries, "calls"), failures: sum(entries, "failures"), rows: entries });
    date.setUTCDate(date.getUTCDate() + 1);
  }
  const max = Math.max(...dailyValues.map(row => row.calls));
  byId("chart-label").textContent = max ? "하루 최대 " + number(max) + "건" : "이 기간에는 집계된 호출이 없습니다.";
  plot.setAttribute("aria-label", label + " 날짜별 호출");
  plot.setAttribute("aria-valuemax", dailyValues.length);
  plot.replaceChildren(...dailyValues.map(({day, calls}, i) => {
    const col = node("div");
    const bar = node("i");
    bar.style.height = calls ? Math.max(2, Math.round(calls * 154 / max)) + "px" : "0";
    const tick = dailyValues.length <= 7 || i % 6 === 2;
    col.append(bar, node("span", tick ? day.slice(5).replace("-", "/") : ""));
    return col;
  }));
  showDay(dailyValues.length - 1, false);
  table(byId("daily").querySelector("div"), ["날짜", "호출", "오류"],
    dailyValues.slice().reverse().map(row => [row.day, row.calls, row.failures]));
}

function renderApis(data, requests, external) {
  const previous = series.value;
  const totals = new Map();
  for (const row of [...requests, ...external]) {
    const total = totals.get(row.operation) || { ...row, calls: 0, failures: 0 };
    total.calls += row.calls;
    total.failures += row.failures;
    totals.set(row.operation, total);
  }
  const sorted = [...totals.values()].sort((a,b) => b.calls - a.calls);
  byId("api-count").textContent = number(sorted.length) + "개 · 호출순";
  series.replaceChildren(new Option("NoLate 전체", "internal"), new Option("외부 API 전체", "external"));
  for (const outside of [false, true]) {
    const group = node("optgroup");
    group.label = outside ? "외부 API" : "NoLate API";
    for (const row of sorted.filter(row => row.external === outside)) {
      group.append(new Option(row.label || row.endpoint, row.operation));
    }
    if (group.childElementCount) series.append(group);
  }
  series.value = totals.has(previous) || previous === "external" ? previous
    : (!requests.length && external.length ? "external" : "internal");
  const buttons = [];
  const display = () => {
    const key = series.value;
    const rows = key === "internal" ? requests : key === "external" ? external
      : [...requests, ...external].filter(row => row.operation === key);
    for (const button of buttons) button.setAttribute("aria-pressed", String(button.value === key));
    chart(data, rows);
  };
  const entries = sorted.map(row => {
    const button = node("button", row.label || row.endpoint);
    button.value = row.operation;
    const path = row.endpoint || "세부 경로 기록 없음";
    if (row.label) button.append(node("small", path));
    button.onclick = () => {
      series.value = series.value === row.operation ? (row.external ? "external" : "internal") : row.operation;
      display();
      if (plot.getBoundingClientRect().top < 0) series.scrollIntoView({block:"center"});
    };
    buttons.push(button);
    return [button, row.calls, row.failures];
  });
  table(byId("requests"), ["기능 및 요청 경로", "호출", "오류"], entries, "이 기간에 집계된 호출이 없습니다.");
  series.onchange = display;
  display();
}

// Earlier servers return just four provider keys and no operation descriptions.
const legacyProviders = {
  TMAP_CAR: { label: "TMAP 이동 시간 · 통합 집계", endpoint: null, external: true },
  TMAP_QUICK_SHARE: { label: "TMAP 빠른 공유 · 통합 집계", endpoint: null, external: true },
  TMAP_TRANSIT: { label: "TMAP 대중교통 경로", endpoint: "POST /transit/routes", external: true },
  GROQ: { label: "Groq 일정 분석·음성 교정", endpoint: "POST /chat/completions", external: true }
};

function render(data) {
  const descriptions = data.operations ?? legacyProviders;
  const usage = data.usage.map(row => ({ ...row, ...(descriptions[row.operation] ?? { endpoint: row.operation, external: false }) }));
  const external = usage.filter(row => row.external);
  const requests = usage.filter(row => !row.external);
  byId("range").textContent = data.from === data.through ? data.from + " · 한국 시간" : data.from + " – " + data.through + " · 한국 시간";
  const stats = [
    ["NoLate API 호출", number(sum(requests, "calls")) + "회", "오류 " + number(sum(requests, "failures")) + "회"],
    ["외부 API 호출", number(sum(external, "calls")) + "회", "오류 " + number(sum(external, "failures")) + "회"],
    ["현재 회원", number(sum(data.accounts, "total")) + "명", "기간 내 가입 " + number(sum(data.accounts, "joined")) + "명"],
    ["답변 대기", number(data.openInquiries) + "건", "미처리 신고 " + number(data.openReports) + "건"],
    ["등록된 일정", number(data.schedules) + "개", "삭제한 일정 제외"]
  ];
  byId("totals").replaceChildren(...stats.map(([title, count, detail]) => {
    const group = node("div");
    const value = node("dd", count);
    value.append(node("small", detail));
    group.append(node("dt", title), value);
    return group;
  }));
  renderApis(data, requests, external);
  table(byId("accounts"), ["가입 방식", "현재", "기간 내 가입"],
    data.accounts.map(row => [methods[row.type] || row.type, row.total, row.joined]), "등록된 회원이 없습니다.");

  byId("badge").textContent = number(data.openInquiries);

  byId("sync").textContent = timestamp(data.asOf) + " 기준";
}

function recent(items) {
  const list = byId("recent");
  list.replaceChildren(...items.slice(0, 3).map(item => {
    const button = node("button");
    button.append(node("span", item.body), node("small", timestamp(item.submittedAt)));
    button.onclick = () => run(async () => {
      byId("filter").value = "true";
      await load(true);
      const input = byId("reply-" + item.id);
      if (input) {
        input.closest("details").open = true;
        input.focus();
      } else {
        byId("heading").focus();
        byId("error").textContent = "문의 목록이 변경됐습니다. 전체 문의에서 확인하세요.";
      }
    });
    return button;
  }));
  if (!items.length) list.append(node("p", "답변을 기다리는 문의가 없습니다."));
}

function ticket(item) {
  const details = node("details");
  const title = node("summary", item.body.length > 70 ? item.body.slice(0, 70) + "…" : item.body);
  title.append(node("small", (item.answer ? "답변 완료" : "답변 대기") + " · " + timestamp(item.submittedAt) + " · #" + item.id));
  details.append(title);
  if (item.body.length > 70 || item.body.includes("\n")) details.append(node("p", item.body));
  if (item.answer) {
    details.append(node("small", timestamp(item.answeredAt) + " 답변"), node("p", item.answer));
    return details;
  }
  const form = node("form");
  const input = node("textarea");
  input.id = "reply-" + item.id;
  input.required = true;
  input.maxLength = 2000;
  const label = node("label", "회원에게 보일 답변 · 최대 2,000자");
  label.htmlFor = input.id;
  const submit = node("button", "답변 등록");
  submit.className = "primary";
  const alert = node("div");
  alert.setAttribute("role", "alert");
  form.append(label, input, submit, alert);
  form.onsubmit = event => {
    event.preventDefault();
    if (!input.value.trim()) return input.focus();
    if (!confirm("등록한 답변은 회원에게 바로 표시되며 수정할 수 없습니다. 등록할까요?")) return;
    run(async () => {
      const saved = await api("/api/admin/inquiries/" + item.id + "/answer", { body: input.value.trim() });
      if (byId("filter").value === "true") {
        const next = details.nextElementSibling || details.previousElementSibling;
        details.remove();
        if (!next) byId("tickets").append(node("p", byId("more").hidden ? "답변을 기다리는 문의가 없습니다." : "이전 문의를 더 불러오세요."));
        (next?.querySelector("summary") || byId("heading")).focus();
        byId("saved").textContent = "#" + saved.id + " 답변을 등록했습니다.";
      } else {
        const done = ticket(saved);
        done.open = true;
        details.replaceWith(done);
        done.querySelector("summary").focus();
      }
      const badge = byId("badge");
      badge.textContent = number(Math.max(0, Number(badge.textContent.replaceAll(",", "")) - 1));
    }, alert);
  };
  details.append(form);
  return details;
}

async function load(showInbox, requestedDays = days, more = false) {
  const filter = byId("filter");
  const query = "?openOnly=" + filter.value + (more ? "&before=" + cursor : "");
  const [data, page] = await Promise.all([
    more ? null : api("/api/admin/overview?days=" + requestedDays),
    api("/api/admin/inquiries" + (showInbox ? query : "?openOnly=true&preview=true"))
  ]);
  if (data) render(data);
  byId("saved").textContent = "";
  if (!showInbox) {
    byId("tickets").replaceChildren();
    recent(page.items);
  } else {
    const list = byId("tickets");
    if (!more) list.replaceChildren();
    else list.querySelector(":scope > p")?.remove();
    list.append(...page.items.map(ticket));
    if (!list.childElementCount) list.append(node("p", filter.value === "true" ? "답변을 기다리는 문의가 없습니다." : "접수된 문의가 없습니다."));
    cursor = page.items.at(-1)?.id;
    byId("more").hidden = !page.hasMore;
    filter.dataset.applied = filter.value;
  }
  days = requestedDays;
  inbox = showInbox;
  byId("login").hidden = true;
  byId("dashboard").hidden = false;
  byId("overview").hidden = inbox;
  byId("inbox").hidden = !inbox;
  byId("period").hidden = byId("range").hidden = inbox;
  byId("heading").textContent = inbox ? "회원 문의" : "대시보드";
  byId(inbox ? "support" : "home").setAttribute("aria-current", "page");
  byId(inbox ? "home" : "support").removeAttribute("aria-current");
}

byId("credentials").onsubmit = event => {
  event.preventDefault();
  run(async () => {
    const { accessToken, refreshToken } = await api("/api/admin/login", {
      username: byId("username").value.trim(), password: byId("password").value
    });
    session = { accessToken, refreshToken };
    byId("password").value = "";
    try {
      await load(false);
      byId("heading").focus();
    } catch (error) {
      session = null;
      throw error;
    }
  });
};
byId("logout").onclick = () => run(async () => {
  if (!discard()) return;
  const { refreshToken } = session;
  reset();
  await api("/api/member/auth/logout", { refreshToken });
});
const discard = () => ![...document.querySelectorAll("#tickets textarea")].some(el => el.value.trim())
  || confirm("작성 중인 답변을 지우고 계속할까요?");
byId("all-tickets").onclick = () => { byId("filter").value = "true"; run(() => load(true)); };
byId("support").onclick = () => { if (!inbox) run(() => load(true)); };
byId("home").onclick = () => { if (inbox && discard()) run(() => load(false)); };
byId("more").onclick = () => run(() => load(true, days, true));
byId("refresh").onclick = () => { if (!inbox || discard()) run(() => load(inbox)); };
byId("filter").onchange = ({ target }) => run(async () => {
  try { if (discard()) await load(true); }
  finally { target.value = target.dataset.applied; }
});
byId("period").onchange = ({ target }) => run(async () => {
  try { await load(false, Number(target.value)); }
  finally { document.querySelector('input[value="' + days + '"]').checked = true; }
});
window.addEventListener("pagehide", reset);
