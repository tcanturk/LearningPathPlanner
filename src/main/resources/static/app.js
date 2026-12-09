const state = {
  skills: [],
  profiles: [],
  activeProfileId: null,
  editingProfileId: null,
  activeTab: "learn", // learn | gaps | coach
  wizardStep: 1,
  draftCurrentSkills: [],
  draftTargetSkillIds: [],
  currentGaps: null,
  currentPathResponse: null,
  collapsedUnits: new Set(),
  expandedNodes: new Set(),
  activeModalContext: null,
  coachChatHistory: [],
  tutorChatHistory: [],
  llmEnabled: false,
  llmMode: "OK",
  llmProvider: "deepseek",
  llmModel: "deepseek-chat"
};

const CODING_CATEGORIES = new Set(["language", "backend", "frontend", "database", "mobile", "devops", "ai", "testing", "custom", "data"]);

async function api(url, options = {}) {
  const res = await fetch(url, {
    headers: { "Content-Type": "application/json", ...(options.headers || {}) },
    ...options
  });
  if (res.status === 204) return null;
  const data = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error(data.error || `Request failed (${res.status})`);
  return data;
}

function showToast(msg) {
  const el = document.getElementById("toast");
  el.textContent = msg;
  el.classList.remove("hidden");
  clearTimeout(window.__toastTimer);
  window.__toastTimer = setTimeout(() => el.classList.add("hidden"), 2800);
}

function showAiNotification(title, message, isFallback = false) {
  const area = document.getElementById("aiNotificationArea");
  const card = document.createElement("div");
  card.className = `ai-notify-card ${isFallback ? "fallback" : ""}`;
  card.innerHTML = `<strong>${escapeHtml(title)}</strong><div class="muted" style="margin-top:0.2rem">${escapeHtml(message)}</div>`;
  area.appendChild(card);
  setTimeout(() => card.remove(), 5500);
}

function escapeHtml(str) {
  return String(str ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

function escapeJsArg(str) {
  return escapeHtml(String(str ?? "")
    .replace(/\\/g, "\\\\")
    .replace(/'/g, "\\'")
    .replace(/\r?\n/g, " "));
}

function similarityBand(score) {
  if (score >= 0.65) return { cls: "high", label: "Close Match" };
  if (score >= 0.35) return { cls: "med", label: "Related" };
  return { cls: "low", label: "New" };
}

/* ---------- Centered AI Compute Popup ---------- */
async function withAiMachine(operationName, asyncFn) {
  const popup = document.getElementById("aiComputePopup");
  if (state.llmEnabled) {
    document.getElementById("aiOpLabel").textContent = operationName;
    popup.classList.remove("hidden");
  }
  try {
    return await asyncFn();
  } finally {
    popup.classList.add("hidden");
  }
}

/* ---------- Bottom Navigation (3 Familiar Mobile Tabs) ---------- */
window.switchAppTab = (tabName) => {
  state.activeTab = tabName;
  ["learn", "gaps", "coach"].forEach(t => {
    const cap = t.charAt(0).toUpperCase() + t.slice(1);
    document.getElementById(`tab${cap}`).classList.toggle("hidden", t !== tabName);
    const navBtn = document.getElementById(`nav${cap}`);
    if (navBtn) navBtn.classList.toggle("active", t === tabName);
  });
  window.scrollTo({ top: 0, behavior: "smooth" });
};

/* ---------- 1 User = 1 Profile Session Gate ---------- */
function openAuthGate() {
  const modal = document.getElementById("authGateModal");
  const box = document.getElementById("existingUsersBox");
  const list = document.getElementById("existingUsersList");
  if (state.profiles.length > 0) {
    box.classList.remove("hidden");
    list.innerHTML = state.profiles.map(p => `
      <button class="user-pick-btn" type="button" onclick="signInAs('${p.id}')">
        <span>👤 ${escapeHtml(p.name)}</span>
        <span class="muted">${escapeHtml(p.goal.title)}</span>
      </button>
    `).join("");
  } else {
    box.classList.add("hidden");
  }
  modal.classList.remove("hidden");
}

window.signInAs = async (profileId) => {
  localStorage.setItem("skillpath_user_id", profileId);
  document.getElementById("authGateModal").classList.add("hidden");
  await selectProfile(profileId);
};

function signOut() {
  localStorage.removeItem("skillpath_user_id");
  state.activeProfileId = null;
  state.currentGaps = null;
  state.currentPathResponse = null;
  state.expandedNodes.clear();
  state.coachChatHistory = [];
  state.tutorChatHistory = [];
  document.getElementById("coachOutput").innerHTML = "";
  document.getElementById("profileMenuBtn").textContent = "👤 User ▾";
  document.getElementById("questTiers").innerHTML = "";
  openAuthGate();
}

async function loadProfiles(selectId = null) {
  state.profiles = await api("/api/profiles");
  if (state.profiles.length === 0) {
    state.activeProfileId = null;
    openAuthGate();
    return;
  }
  const savedId = selectId || localStorage.getItem("skillpath_user_id");
  if (savedId && state.profiles.some(p => p.id === savedId)) {
    await window.signInAs(savedId);
  } else {
    openAuthGate();
  }
}

async function selectProfile(profileId) {
  state.activeProfileId = profileId;
  state.coachChatHistory = [];
  document.getElementById("coachOutput").innerHTML = "";
  const profile = state.profiles.find(p => p.id === profileId);
  document.getElementById("profileMenuBtn").textContent = `👤 ${profile?.name || "User"} ▾`;
  await refreshGapsAndPath(false);
}

async function refreshGapsAndPath(rebuild = false) {
  if (!state.activeProfileId) return;
  const [gaps, pathResp] = await Promise.all([
    api(`/api/profiles/${state.activeProfileId}/gaps`),
    api(`/api/profiles/${state.activeProfileId}/path${rebuild ? "?rebuild=true" : ""}`)
  ]);
  state.currentGaps = gaps;
  state.currentPathResponse = pathResp;
  renderAll();
}

/* ---------- Topic Helpers & Prerequisite Locking ---------- */
function getUnitTopics(step) {
  if (step.coreTopics && step.coreTopics.length > 0) {
    return step.coreTopics.map((t, idx) => ({
      ...t,
      id: t.id || `t${idx + 1}`,
      dependsOn: t.dependsOn || (idx === 0 ? [] : [`t${idx}`]),
      children: t.children || []
    }));
  }
  return [{
    id: "t1",
    title: `${step.skillName} Fundamentals`,
    explanation: step.milestoneNote || `Learn core concepts of ${step.skillName}.`,
    example: `// Starter exercise for ${step.skillName}`,
    practiceTask: `Build a small working example in ${step.skillName}.`,
    dependsOn: [],
    children: []
  }];
}

function computeTopicDepths(topics) {
  const byId = new Map(topics.map(t => [t.id, t]));
  const depthMap = new Map();
  function depthOf(id, seen = new Set()) {
    if (depthMap.has(id)) return depthMap.get(id);
    if (seen.has(id)) return 0;
    seen.add(id);
    const topic = byId.get(id);
    if (!topic || !topic.dependsOn || topic.dependsOn.length === 0) {
      depthMap.set(id, 0);
      return 0;
    }
    const d = 1 + Math.max(...topic.dependsOn.map(dep => depthOf(dep, seen)));
    depthMap.set(id, d);
    return d;
  }
  topics.forEach(t => depthOf(t.id));
  return depthMap;
}

function isTopicUnlocked(step, topic, siblingList) {
  const steps = state.currentPathResponse?.path?.steps || [];
  const stepDoneMap = new Map(steps.map(s => [s.skillName, s.status === "DONE" || s.status === "SKIPPED"]));
  const prereqUnitsMet = (step.prerequisiteNames || []).every(p => stepDoneMap.get(p) === true);
  if (!prereqUnitsMet) return false;
  const completedSet = new Set(step.completedSubTopics || []);
  return (topic.dependsOn || []).every(depId => {
    const depTopic = siblingList.find(x => x.id === depId);
    return depTopic && (step.status === "DONE" || completedSet.has(depTopic.title));
  });
}

function computeProgress(steps) {
  let total = 0;
  let done = 0;
  let nextItem = null;
  for (const step of steps) {
    const topics = getUnitTopics(step);
    const completedSet = new Set(step.completedSubTopics || []);
    for (const topic of topics) {
      total++;
      const isDone = step.status === "DONE" || completedSet.has(topic.title);
      if (isDone) done++;
      else if (!nextItem && isTopicUnlocked(step, topic, topics)) {
        nextItem = { step, topic };
      }
    }
  }
  const percent = total === 0 ? 100 : Math.round((done * 100) / total);
  return { total, done, xp: done * 25, percent, nextItem };
}

/* ---------- Render All 3 Screens ---------- */
function renderAll() {
  const pathResp = state.currentPathResponse;
  const gaps = state.currentGaps;
  if (!pathResp) return;

  const { path } = pathResp;
  const prog = computeProgress(path.steps);

  // Top Bar
  document.getElementById("hudProgressFill").style.width = `${prog.percent}%`;
  document.getElementById("hudPts").textContent = `${prog.percent}% · ${prog.xp} XP`;

  // Hero "Next Up" Card
  document.getElementById("hudGoalTitle").textContent = path.goalTitle;
  document.getElementById("nextUpMeta").textContent = `${prog.done} of ${prog.total} steps completed`;
  const nextBtn = document.getElementById("nextQuestBtn");
  if (prog.nextItem) {
    document.getElementById("nextUpTitle").textContent =
      `${prog.nextItem.step.skillName}: ${prog.nextItem.topic.title}`;
    nextBtn.disabled = false;
    nextBtn.textContent = "Start ▶";
    nextBtn.onclick = () => openTopicDetail(prog.nextItem.step.id, prog.nextItem.topic.id);
  } else {
    document.getElementById("nextUpTitle").textContent =
      prog.total > 0 ? "🎉 All Steps Completed!" : "Add a target skill to begin";
    nextBtn.disabled = true;
    nextBtn.textContent = "Done ✓";
  }

  document.getElementById("changeLogList").innerHTML =
    (path.changeLog || []).slice().reverse().map(e => `<li>${escapeHtml(e)}</li>`).join("");

  renderWindingPath(path.steps, prog);
  renderGapsScreen(gaps);
}

function renderWindingPath(steps, prog) {
  const container = document.getElementById("questTiers");
  if (steps.length === 0) {
    container.innerHTML = `<div class="panel"><p class="muted">No missing skills yet! Switch to the <strong>Skills</strong> tab to add skills or update your goal.</p></div>`;
    return;
  }

  container.innerHTML = steps.map((step, unitIdx) => {
    const band = similarityBand(step.similarityScore);
    const topics = getUnitTopics(step);
    const completedSet = new Set(step.completedSubTopics || []);
    const doneCount = step.status === "DONE" ? topics.length : topics.filter(t => completedSet.has(t.title)).length;
    const isCollapsed = state.collapsedUnits.has(step.id);

    const depths = computeTopicDepths(topics);
    const rowsMap = new Map();
    topics.forEach(t => {
      const d = depths.get(t.id) || 0;
      if (!rowsMap.has(d)) rowsMap.set(d, []);
      rowsMap.get(d).push(t);
    });
    const sortedDepths = [...rowsMap.keys()].sort((a, b) => a - b);

    const rowsHtml = sortedDepths.map((d, rowIdx) => {
      const rowTopics = rowsMap.get(d);
      const prevAllDone = rowIdx > 0 && rowsMap.get(sortedDepths[rowIdx - 1]).every(
        pt => step.status === "DONE" || completedSet.has(pt.title)
      );
      const connector = rowIdx > 0 ? `<div class="path-connector ${prevAllDone ? "done" : ""}"></div>` : "";

      const nodesHtml = rowTopics.map(topic => {
        const key = `${step.id}::${topic.id}`;
        const isDone = step.status === "DONE" || completedSet.has(topic.title);
        const unlocked = isTopicUnlocked(step, topic, topics);
        const isNext = prog.nextItem && prog.nextItem.step.id === step.id && prog.nextItem.topic.id === topic.id;

        let orbCls = `sim-${band.cls}`;
        let icon = topic.id.replace("t", "");
        if (isDone) { orbCls = "is-done"; icon = "✓"; }
        else if (isNext) { orbCls = "is-next"; icon = "▶"; }
        else if (!unlocked) { orbCls = "is-locked"; icon = "🔒"; }

        const children = topic.children || [];
        const isExpanded = children.length > 0 && state.expandedNodes.has(key);

        const subBtn = children.length > 0
          ? `<button class="sub-pill-hint" type="button" onclick="toggleSubNodes('${step.id}', '${topic.id}')">${isExpanded ? "▾" : "▸"} ${children.length} sub-steps</button>`
          : "";

        const subStackHtml = isExpanded ? `
          <div class="substeps-stack">
            ${children.map((ch, cIdx) => {
              const chDone = step.status === "DONE" || completedSet.has(ch.title);
              const chUnlocked = unlocked && (ch.dependsOn || []).every(depId => {
                const dep = children.find(x => x.id === depId);
                return dep && (step.status === "DONE" || completedSet.has(dep.title));
              });
              const dotCls = chDone ? "is-done" : (!chUnlocked ? "is-locked" : "");
              const dotIcon = chDone ? "✓" : (!chUnlocked ? "🔒" : `${cIdx + 1}`);
              return `
                <button class="substep-item" type="button" onclick="openSubTopicDetail('${step.id}', '${topic.id}', '${ch.id}')">
                  <span class="substep-dot ${dotCls}">${dotIcon}</span>
                  <span>${escapeHtml(ch.title)}</span>
                </button>
              `;
            }).join("")}
          </div>
        ` : "";

        return `
          <div class="step-node-col">
            <button class="step-orb ${orbCls}" type="button" onclick="handleNodeTap('${step.id}', '${topic.id}')">${icon}</button>
            <span class="step-title">${escapeHtml(topic.title)}</span>
            ${subBtn}
            ${subStackHtml}
          </div>
        `;
      }).join("");

      return `${connector}<div class="step-row">${nodesHtml}</div>`;
    }).join("");

    return `
      <div class="unit-card">
        <button class="unit-header-btn sim-${band.cls}" type="button" onclick="toggleUnitFold('${step.id}')">
          <div>
            <div class="unit-kicker">Unit ${unitIdx + 1} · ${Math.round(step.similarityScore * 100)}% ${band.label}</div>
            <h3>${escapeHtml(step.skillName)}</h3>
          </div>
          <span>${doneCount}/${topics.length} ${isCollapsed ? "▸" : "▾"}</span>
        </button>
        <div class="unit-steps ${isCollapsed ? "hidden" : ""}">${rowsHtml}</div>
      </div>
    `;
  }).join("");
}

function renderGapsScreen(gaps) {
  const bridges = gaps?.bridgeRecommendations || [];
  const bridgeSec = document.getElementById("bridgeSection");
  if (bridges.length > 0) {
    bridgeSec.classList.remove("hidden");
    document.getElementById("bridgeStrip").innerHTML = bridges.map(b => `
      <div class="gap-row-card">
        <div>
          <strong>${escapeHtml(b.skillName)}</strong>
          <p class="muted">Replaces ${escapeHtml(b.replacesOrFrom)}</p>
        </div>
        <button class="btn btn-emerald btn-sm" type="button" onclick="addSuggestedGapSkill('${escapeJsArg(b.skillName)}')">+ Add</button>
      </div>
    `).join("");
  } else {
    bridgeSec.classList.add("hidden");
  }

  const missing = gaps?.missingSkills || [];
  document.getElementById("gapCountLabel").textContent = `${missing.filter(m => !m.excluded).length} active`;
  document.getElementById("gapCardsList").innerHTML = missing.length > 0
    ? missing.map(g => {
        const band = similarityBand(g.similarityScore);
        const pct = Math.round(g.similarityScore * 100);
        return `
          <div class="gap-row-card ${g.excluded ? "excluded" : ""}">
            <div>
              <strong>${escapeHtml(g.name)}</strong>
              <p class="muted">${pct}% match · ${escapeHtml(g.similarityReason || g.reason)}</p>
              <div class="sim-bar-mini ${band.cls}"><div style="width:${pct}%"></div></div>
            </div>
            ${g.excluded
              ? `<button class="btn btn-outline btn-sm" type="button" onclick="toggleGapKey('${g.key}', false)">Restore</button>`
              : `<button class="btn btn-ghost btn-sm" type="button" onclick="toggleGapKey('${g.key}', true)">Remove</button>`}
          </div>
        `;
      }).join("")
    : `<p class="muted">No missing skills detected for your goal.</p>`;
}

/* ---------- Tap Interactions ---------- */
window.toggleUnitFold = (stepId) => {
  if (state.collapsedUnits.has(stepId)) state.collapsedUnits.delete(stepId);
  else state.collapsedUnits.add(stepId);
  renderAll();
};

window.toggleSubNodes = (stepId, topicId) => {
  const key = `${stepId}::${topicId}`;
  if (state.expandedNodes.has(key)) state.expandedNodes.delete(key);
  else state.expandedNodes.add(key);
  renderAll();
};

window.handleNodeTap = (stepId, topicId) => {
  openTopicDetail(stepId, topicId);
};

window.toggleGapKey = async (key, remove) => {
  await api(`/api/profiles/${state.activeProfileId}/gaps/adjust`, {
    method: "POST",
    body: JSON.stringify(remove ? { removeSkillKeys: [key] } : { restoreSkillKeys: [key] })
  });
  await refreshGapsAndPath(true);
  showToast(remove ? "Removed from path" : "Restored to path");
};

window.addSuggestedGapSkill = async (skillName) => {
  await api(`/api/profiles/${state.activeProfileId}/gaps/adjust`, {
    method: "POST",
    body: JSON.stringify({ addSkills: [skillName] })
  });
  await refreshGapsAndPath(true);
  showToast(`Added ${skillName} to your path!`);
};

/* ---------- Clean 3-Step Guided Lesson Sheet ---------- */
function formatExplanationHtml(text) {
  const clean = String(text || "").trim();
  if (!clean) return "";
  // Split into sentences while avoiding common abbreviations like e.g., i.e., vs.
  const sentences = clean
    .replace(/\b(e\.g|i\.e|vs)\./gi, "$1__DOT__")
    .split(/(?<=[.!?])\s+/)
    .map(s => s.replace(/__DOT__/g, ".").trim())
    .filter(Boolean);
  if (sentences.length <= 1) {
    return `<p class="lesson-lead">${escapeHtml(clean)}</p>`;
  }
  const [lead, ...rest] = sentences;
  return `
    <p class="lesson-lead">${escapeHtml(lead)}</p>
    <ul class="lesson-points">
      ${rest.map(item => `<li>${escapeHtml(item)}</li>`).join("")}
    </ul>
  `;
}

window.setLessonStep = (stepNum) => {
  const ctx = state.activeModalContext;
  if (!ctx) return;
  ctx.lessonStep = stepNum;
  const map = [
    { num: 1, btn: "tabLessonBtn", panel: "tabPanelLesson" },
    { num: 2, btn: "tabPlaygroundBtn", panel: "tabPanelPlayground" },
    { num: 3, btn: "tabQuizBtn", panel: "tabPanelQuiz" }
  ];
  map.forEach(item => {
    const btn = document.getElementById(item.btn);
    const panel = document.getElementById(item.panel);
    btn.classList.toggle("active", item.num === stepNum);
    btn.classList.toggle("done-step", item.num < stepNum);
    panel.classList.toggle("hidden", item.num !== stepNum);
  });
  renderLessonFooter();
};

function renderLessonFooter() {
  const ctx = state.activeModalContext;
  if (!ctx) return;
  const { step, topic, isDone, unlocked, reqText, isCoding, lessonStep } = ctx;
  const footer = document.getElementById("missionFooter");
  const step2Name = isCoding ? "Try Code" : "Practice";

  if (!unlocked && !isDone) {
    footer.innerHTML = `<button class="btn btn-outline btn-full" disabled>🔒 Complete "${escapeHtml(reqText)}" First</button>`;
    return;
  }

  if (lessonStep === 1) {
    footer.innerHTML = isDone
      ? `<button class="btn btn-ghost" type="button" onclick="toggleTopicDone('${step.id}', '${escapeJsArg(topic.title)}', false)">Undo ✓</button>
         <button class="btn btn-primary" style="flex:1" type="button" onclick="setLessonStep(2)">Next: ${step2Name} →</button>`
      : `<button class="btn btn-ghost" type="button" onclick="toggleTopicDone('${step.id}', '${escapeJsArg(topic.title)}', true)">✓ Done</button>
         <button class="btn btn-primary" style="flex:1" type="button" onclick="setLessonStep(2)">Next: ${step2Name} →</button>`;
  } else if (lessonStep === 2) {
    footer.innerHTML = `
      <button class="btn btn-ghost" type="button" onclick="setLessonStep(1)">← Back</button>
      <button class="btn btn-primary" style="flex:1" type="button" onclick="setLessonStep(3)">Next: Quick Quiz →</button>
    `;
  } else {
    footer.innerHTML = isDone
      ? `<button class="btn btn-ghost" type="button" onclick="setLessonStep(2)">← Back</button>
         <button class="btn btn-outline" style="flex:1" type="button" onclick="toggleTopicDone('${step.id}', '${escapeJsArg(topic.title)}', false)">Mark Incomplete</button>`
      : `<button class="btn btn-ghost" type="button" onclick="setLessonStep(2)">← Back</button>
         <button class="btn btn-emerald" style="flex:1" type="button" onclick="toggleTopicDone('${step.id}', '${escapeJsArg(topic.title)}', true)">Complete Step (+25 XP) ✓</button>`;
  }
}

window.openTopicDetail = (stepId, topicId) => {
  const step = state.currentPathResponse?.path?.steps?.find(s => s.id === stepId);
  if (!step) return;
  const topics = getUnitTopics(step);
  const topic = topics.find(t => t.id === topicId) || topics[0];
  renderLessonSheet(step, topic, topics, null);
};

window.openSubTopicDetail = (stepId, parentTopicId, subId) => {
  const step = state.currentPathResponse?.path?.steps?.find(s => s.id === stepId);
  if (!step) return;
  const parent = getUnitTopics(step).find(t => t.id === parentTopicId);
  const sub = parent?.children?.find(c => c.id === subId);
  if (!sub) return;
  renderLessonSheet(step, sub, parent.children, parentTopicId);
};

function renderLessonSheet(step, topic, siblingList, parentTopicId) {
  const completedSet = new Set(step.completedSubTopics || []);
  const isDone = step.status === "DONE" || completedSet.has(topic.title);
  const parentTopics = getUnitTopics(step);
  const parentTopic = parentTopicId ? parentTopics.find(t => t.id === parentTopicId) : null;
  const unlocked = parentTopic
    ? isTopicUnlocked(step, parentTopic, parentTopics) && isTopicUnlocked(step, topic, siblingList)
    : isTopicUnlocked(step, topic, siblingList);
  const depTitles = (topic.dependsOn || [])
    .map(d => siblingList.find(x => x.id === d)?.title)
    .filter(Boolean);
  const reqText = depTitles[0] || step.prerequisiteNames?.[0] || "previous step";
  const isCoding = CODING_CATEGORIES.has((step.category || "").toLowerCase());

  state.activeModalContext = { step, topic, parentTopicId, isDone, unlocked, reqText, isCoding, lessonStep: 1 };

  const band = similarityBand(step.similarityScore);
  document.getElementById("missionBadge").textContent = step.skillName;
  document.getElementById("missionMatchPill").textContent = `${Math.round(step.similarityScore * 100)}% ${band.label}`;
  document.getElementById("missionTitle").textContent = topic.title;

  const prereqEl = document.getElementById("missionPrereqs");
  if (depTitles.length > 0) {
    prereqEl.textContent = `Requires: ${depTitles.join(", ")}`;
    prereqEl.classList.remove("hidden");
  } else {
    prereqEl.classList.add("hidden");
  }

  document.getElementById("missionExplanation").innerHTML = formatExplanationHtml(topic.explanation);
  const hasCode = Boolean((topic.example || "").trim());
  document.getElementById("missionCodeWrap").classList.toggle("hidden", !hasCode);
  document.getElementById("missionCode").textContent = topic.example || "";

  document.getElementById("step2Label").textContent = isCoding ? "Try Code" : "Practice";
  document.getElementById("playgroundEditorWrap").classList.toggle("hidden", !isCoding);
  document.getElementById("splitSubTopicsBtn").classList.toggle("hidden", Boolean(parentTopicId));

  document.getElementById("playgroundChallengeText").textContent = topic.practiceTask;
  document.getElementById("pgLangBadge").textContent = `${step.skillName} Playground`;
  document.getElementById("playgroundEditor").value = `${topic.example}\n\n// TODO: ${topic.practiceTask}\n`;
  document.getElementById("playgroundConsole").classList.add("hidden");
  document.getElementById("aiHelperDrawer").classList.add("hidden");
  document.getElementById("teachOutput").classList.add("hidden");
  document.getElementById("tutorQuestionInput").value = "";
  document.getElementById("quizContainer").innerHTML = "";
  state.tutorChatHistory = [];

  setLessonStep(1);
  document.getElementById("questMissionModal").classList.remove("hidden");
}

window.toggleTopicDone = async (stepId, topicTitle, markDone) => {
  const step = state.currentPathResponse?.path?.steps?.find(s => s.id === stepId);
  if (!step) return;
  const topics = getUnitTopics(step);
  const set = new Set(step.completedSubTopics || []);
  if (markDone) set.add(topicTitle); else set.delete(topicTitle);
  const topLevelDone = topics.filter(t => set.has(t.title)).length;
  const nextStatus = topLevelDone === topics.length ? "DONE" : (set.size > 0 ? "IN_PROGRESS" : "PENDING");

  const updated = await api(`/api/profiles/${state.activeProfileId}/path/steps/${encodeURIComponent(stepId)}`, {
    method: "PATCH",
    body: JSON.stringify({ status: nextStatus, completedSubTopics: Array.from(set) })
  });
  state.currentPathResponse = updated;
  document.getElementById("questMissionModal").classList.add("hidden");
  renderAll();
  showToast(markDone ? "Nice work! +25 XP ✓" : "Step reset");
};

/* ---------- AI Learning Actions (Profile Brief + Chat History) ---------- */
async function runTeachMe(question = null) {
  const ctx = state.activeModalContext;
  if (!ctx || !state.activeProfileId) return;
  const out = document.getElementById("teachOutput");
  out.classList.remove("hidden");
  const historyPayload = state.tutorChatHistory.slice(-6);
  try {
    const resp = await withAiMachine(`TEACHING "${ctx.topic.title.toUpperCase()}"...`, () =>
      api(`/api/agent/teach/${state.activeProfileId}/${encodeURIComponent(ctx.step.id)}`, {
        method: "POST",
        body: JSON.stringify({
          topicTitle: ctx.topic.title,
          question,
          history: historyPayload
        })
      })
    );
    if (resp.fallbackUsed && resp.fallbackReason) {
      showAiNotification("⚠ Fallback Used", resp.fallbackReason, true);
    }
    const userLabel = question || `Explain ${ctx.topic.title} using my stack`;
    const replySummary = resp.answerToQuestion || resp.explanation;
    state.tutorChatHistory.push(
      { role: "user", text: userLabel },
      { role: "assistant", text: replySummary }
    );
    document.getElementById("tutorQuestionInput").value = "";

    const priorTurns = state.tutorChatHistory.slice(0, -2);
    const priorHtml = priorTurns.length > 0
      ? `<div class="chat-history-mini">${priorTurns.map(t => `
          <div class="chat-bubble ${t.role === "user" ? "is-user" : "is-ai"}">${escapeHtml(t.text)}</div>
        `).join("")}</div>`
      : "";

    out.innerHTML = `
      ${priorHtml}
      <div class="chat-bubble is-user">${escapeHtml(userLabel)}</div>
      <div class="chat-bubble is-ai">
        <strong>✨ ${escapeHtml(resp.source)}${resp.fallbackUsed ? " (offline)" : ""}</strong>
        ${resp.answerToQuestion ? `<p style="margin:0.35rem 0"><strong>Answer:</strong> ${escapeHtml(resp.answerToQuestion)}</p>` : ""}
        <p style="margin:0.35rem 0">${escapeHtml(resp.analogyFromKnown)}</p>
        <p style="margin:0.35rem 0">${escapeHtml(resp.explanation)}</p>
        ${resp.codeExample ? `<pre class="code-box" style="margin-top:0.4rem"><code>${escapeHtml(resp.codeExample)}</code></pre>` : ""}
      </div>
    `;
  } catch (err) {
    out.innerHTML = `<p class="muted">${escapeHtml(err.message)}</p>`;
  }
}

async function runSplitSubTopics() {
  const ctx = state.activeModalContext;
  if (!ctx || !state.activeProfileId) return;
  document.getElementById("questMissionModal").classList.add("hidden");
  try {
    const resp = await withAiMachine(`SPLITTING "${ctx.topic.title.toUpperCase()}"...`, () =>
      api(`/api/agent/tutor/${state.activeProfileId}/${encodeURIComponent(ctx.step.id)}`, {
        method: "POST",
        body: JSON.stringify({ focusTopic: ctx.topic.title, parentTopicId: ctx.topic.id })
      })
    );
    if (resp.updatedPath) {
      state.currentPathResponse = resp.updatedPath;
      state.expandedNodes.add(`${ctx.step.id}::${ctx.topic.id}`);
      renderAll();
      showAiNotification("🌿 Sub-Steps Added", resp.summary || `${resp.subTopics.length} sub-steps saved.`, resp.fallbackUsed);
    }
  } catch (err) {
    showAiNotification("Error", err.message, true);
  }
}

async function runPlaygroundEvaluate() {
  const ctx = state.activeModalContext;
  if (!ctx || !state.activeProfileId) return;
  const consoleEl = document.getElementById("playgroundConsole");
  consoleEl.classList.remove("hidden", "passed", "failed");
  consoleEl.innerHTML = `<p class="muted">Checking your code...</p>`;
  try {
    const resp = await withAiMachine(`CHECKING ${ctx.step.skillName.toUpperCase()} CODE...`, () =>
      api(`/api/agent/playground/${state.activeProfileId}/${encodeURIComponent(ctx.step.id)}`, {
        method: "POST",
        body: JSON.stringify({
          topicTitle: ctx.topic.title,
          exercisePrompt: ctx.topic.practiceTask,
          userCode: document.getElementById("playgroundEditor").value
        })
      })
    );
    if (resp.fallbackUsed && resp.fallbackReason) {
      showAiNotification("⚠ Playground Fallback", resp.fallbackReason, true);
    }
    consoleEl.classList.add(resp.passed ? "passed" : "failed");
    consoleEl.innerHTML = `
      <strong>${resp.passed ? "✅ Passed!" : "🔧 Almost there"}</strong>
      <pre class="pg-output-pre">${escapeHtml(resp.simulatedOutput)}</pre>
      <p>${escapeHtml(resp.feedback)}</p>
      ${resp.hint ? `<p class="muted"><strong>Hint:</strong> ${escapeHtml(resp.hint)}</p>` : ""}
      ${resp.improvedSnippet ? `<pre class="code-box"><code>${escapeHtml(resp.improvedSnippet)}</code></pre>` : ""}
    `;
  } catch (err) {
    consoleEl.innerHTML = `<p class="muted">${escapeHtml(err.message)}</p>`;
  }
}

async function runGenerateQuiz() {
  const ctx = state.activeModalContext;
  if (!ctx || !state.activeProfileId) return;
  const box = document.getElementById("quizContainer");
  box.innerHTML = `<p class="muted">Creating quick check...</p>`;
  try {
    const resp = await withAiMachine(`CREATING QUICK QUIZ...`, () =>
      api(`/api/agent/quiz/${state.activeProfileId}/${encodeURIComponent(ctx.step.id)}`, {
        method: "POST",
        body: JSON.stringify({ focusTopic: ctx.topic.title })
      })
    );
    if (resp.fallbackUsed && resp.fallbackReason) {
      showAiNotification("⚠ Quiz Fallback", resp.fallbackReason, true);
    }
    box.innerHTML = resp.questions.map((q, qIdx) => `
      <div class="quiz-card" id="quizCard${qIdx}">
        <strong>${qIdx + 1}. ${escapeHtml(q.question)}</strong>
        ${q.options.map((opt, oIdx) => `
          <button class="quiz-opt" type="button"
            onclick="answerQuiz(${qIdx}, ${oIdx}, ${q.correctIndex}, '${escapeJsArg(q.explanation)}')">
            ${escapeHtml(opt)}
          </button>
        `).join("")}
        <p class="muted hidden" id="quizExp${qIdx}"></p>
      </div>
    `).join("");
  } catch (err) {
    box.innerHTML = `<p class="muted">${escapeHtml(err.message)}</p>`;
  }
}

window.answerQuiz = (qIdx, selectedIdx, correctIdx, explanation) => {
  const card = document.getElementById(`quizCard${qIdx}`);
  card.querySelectorAll(".quiz-opt").forEach((btn, i) => {
    btn.disabled = true;
    if (i === correctIdx) btn.classList.add("correct");
    else if (i === selectedIdx) btn.classList.add("wrong");
  });
  const exp = document.getElementById(`quizExp${qIdx}`);
  exp.textContent = (selectedIdx === correctIdx ? "✓ Correct! " : "✗ ") + explanation;
  exp.classList.remove("hidden");
};

async function runGapInsightsPopup() {
  if (!state.activeProfileId) return;
  try {
    const resp = await withAiMachine("ANALYZING SKILL GAPS & BRIDGES...", () =>
      api(`/api/agent/gap-insights/${state.activeProfileId}`, { method: "POST" })
    );
    document.getElementById("gapInsightsSummary").textContent = resp.summary;
    const suggestions = resp.suggestedSkills || [];
    document.getElementById("gapInsightsSuggestions").innerHTML = suggestions.length > 0
      ? suggestions.map(name => `
          <div class="gap-row-card">
            <strong>${escapeHtml(name)}</strong>
            <button class="btn btn-emerald btn-sm" onclick="addSuggestedGapSkill('${escapeJsArg(name)}'); this.disabled=true; this.textContent='Added ✓'">+ Add</button>
          </div>
        `).join("")
      : `<p class="muted">Your roadmap already covers the key skills!</p>`;
    document.getElementById("gapInsightsModal").classList.remove("hidden");
  } catch (err) {
    showAiNotification("AI Gap Error", err.message, true);
  }
}

window.quickCoachPrompt = (text) => {
  document.getElementById("coachQuestionInput").value = text;
  askCoach();
};

async function askCoach() {
  if (!state.activeProfileId) return;
  const input = document.getElementById("coachQuestionInput");
  const question = input.value.trim() || null;
  const out = document.getElementById("coachOutput");
  const historyPayload = state.coachChatHistory.slice(-6);
  try {
    const resp = await withAiMachine("COACH IS THINKING...", () =>
      api("/api/agent/recommend", {
        method: "POST",
        body: JSON.stringify({
          profileId: state.activeProfileId,
          focusQuestion: question,
          history: historyPayload
        })
      })
    );
    if (resp.fallbackUsed && resp.fallbackReason) {
      showAiNotification("⚠ Coach Fallback", resp.fallbackReason, true);
    }
    const userLabel = question || "Review my profile & suggest next steps";
    state.coachChatHistory.push(
      { role: "user", text: userLabel },
      { role: "assistant", text: resp.summary }
    );
    input.value = "";

    const threadHtml = state.coachChatHistory.map(t => `
      <div class="chat-bubble ${t.role === "user" ? "is-user" : "is-ai"}">
        ${t.role === "assistant" ? `<strong>🤖 Coach</strong><div style="margin-top:0.2rem">${escapeHtml(t.text)}</div>` : escapeHtml(t.text)}
      </div>
    `).join("");

    out.innerHTML = `
      <div class="panel">
        <div class="panel-head">
          <strong>💬 Conversation (with Profile Brief)</strong>
          <button class="btn btn-ghost btn-sm" type="button" onclick="clearCoachChat()">Clear</button>
        </div>
        <div class="stack-list">${threadHtml}</div>
      </div>
      ${resp.advice.map(a => `
        <div class="panel">
          <strong>${escapeHtml(a.skillName)}</strong>
          <p class="muted">${escapeHtml(a.whyItMatters)}</p>
          <div class="exercise-box"><strong>Mini-project:</strong> ${escapeHtml(a.miniProject)}</div>
        </div>
      `).join("")}
    `;
  } catch (err) {
    out.innerHTML = `<div class="panel"><p class="muted">${escapeHtml(err.message)}</p></div>`;
  }
}

window.clearCoachChat = () => {
  state.coachChatHistory = [];
  document.getElementById("coachOutput").innerHTML = "";
};

/* ---------- 2-Step Onboarding Wizard ---------- */
function populateSkillPickers() {
  document.getElementById("skillAutocompleteList").innerHTML = state.skills
    .slice().sort((a, b) => a.name.localeCompare(b.name))
    .map(s => `<option value="${escapeHtml(s.name)}">${escapeHtml(s.category)}</option>`)
    .join("");
  filterPicker(1);
  filterPicker(2);
}

function filterPicker(stepNum) {
  const q = document.getElementById(`skillSearchInput${stepNum}`).value.trim().toLowerCase();
  const sel = document.getElementById(stepNum === 1 ? "knownSkillSelect" : "targetSkillSelect");
  const filtered = state.skills
    .filter(s => !q || s.name.toLowerCase().includes(q) || s.category.toLowerCase().includes(q))
    .sort((a, b) => a.name.localeCompare(b.name));
  sel.innerHTML = filtered.map(s => `<option value="${s.id}">${escapeHtml(s.name)} (${s.category})</option>`).join("");
}

function renderDraftChips() {
  document.getElementById("currentSkillsList").innerHTML = state.draftCurrentSkills.map((s, idx) => `
    <span class="chip">${escapeHtml(s.name)} · ${s.level.toLowerCase()} <button type="button" onclick="removeDraftCurrent(${idx})">×</button></span>
  `).join("") || `<span class="muted">None yet</span>`;

  document.getElementById("targetSkillsList").innerHTML = state.draftTargetSkillIds.map(id => {
    const skill = state.skills.find(s => s.id === id);
    return `<span class="chip">${escapeHtml(skill ? skill.name : id)} <button type="button" onclick="removeDraftTarget(${id})">×</button></span>`;
  }).join("") || `<span class="muted">Pick 1 or more target stacks</span>`;

  const known = state.draftCurrentSkills.map(s => s.name).join(", ") || "None";
  const targets = state.draftTargetSkillIds.map(id => state.skills.find(s => s.id === id)?.name).filter(Boolean).join(", ") || "None";
  document.getElementById("wizardConfirmSummary").innerHTML = `
    <strong>Summary</strong>
    <p class="muted"><strong>Known:</strong> ${escapeHtml(known)}</p>
    <p class="muted"><strong>Goal:</strong> ${escapeHtml(targets)}</p>
  `;
}

window.removeDraftCurrent = (idx) => { state.draftCurrentSkills.splice(idx, 1); renderDraftChips(); };
window.removeDraftTarget = (id) => { state.draftTargetSkillIds = state.draftTargetSkillIds.filter(x => x !== id); renderDraftChips(); };

function setWizardStep(step) {
  state.wizardStep = step;
  document.getElementById("wizardStepBadge").textContent = `STEP ${step} OF 2`;
  document.getElementById("wizardTitle").textContent = step === 1 ? "What Do You Know?" : "What Is Your Goal?";
  document.getElementById("wizardStep1").classList.toggle("hidden", step !== 1);
  document.getElementById("wizardStep2").classList.toggle("hidden", step !== 2);
  document.getElementById("wizardBackBtn").classList.toggle("hidden", step === 1);
  document.getElementById("wizardNextBtn").classList.toggle("hidden", step === 2);
  document.getElementById("wizardConfirmBtn").classList.toggle("hidden", step === 1);
  renderDraftChips();
}

function openWizardModal(isNew) {
  document.getElementById("wizardModal").classList.remove("hidden");
  if (isNew) {
    state.editingProfileId = null;
    document.getElementById("learnerName").value = "";
    document.getElementById("goalTitle").value = "";
    document.getElementById("experienceSummary").value = "";
    state.draftCurrentSkills = [];
    state.draftTargetSkillIds = [];
  } else {
    const p = state.profiles.find(x => x.id === state.activeProfileId);
    if (!p) return openWizardModal(true);
    state.editingProfileId = p.id;
    document.getElementById("learnerName").value = p.name;
    document.getElementById("goalType").value = p.goal.type;
    document.getElementById("goalTitle").value = p.goal.title;
    document.getElementById("experienceSummary").value = p.experienceSummary || "";
    state.draftCurrentSkills = p.currentSkills.map(s => ({ ...s }));
    state.draftTargetSkillIds = [...p.goal.targetSkillIds];
  }
  setWizardStep(1);
}

/* ---------- Events ---------- */
function bindEvents() {
  document.addEventListener("click", (e) => {
    if (!e.target.closest("#profileMenuWrap")) document.getElementById("profileMenu").classList.add("hidden");
  });
  document.getElementById("profileMenuBtn").addEventListener("click", (e) => {
    e.stopPropagation();
    document.getElementById("profileMenu").classList.toggle("hidden");
  });

  document.getElementById("createAccountBtn").addEventListener("click", () => {
    document.getElementById("authGateModal").classList.add("hidden");
    openWizardModal(true);
  });
  document.getElementById("editProfileBtn").addEventListener("click", () => {
    document.getElementById("profileMenu").classList.add("hidden");
    openWizardModal(false);
  });
  document.getElementById("editProfileBtn2").addEventListener("click", () => openWizardModal(false));
  document.getElementById("signOutBtn").addEventListener("click", () => {
    document.getElementById("profileMenu").classList.add("hidden");
    signOut();
  });
  document.getElementById("themeToggleBtn").addEventListener("click", () => {
    document.getElementById("profileMenu").classList.add("hidden");
    const html = document.documentElement;
    html.setAttribute("data-theme", html.getAttribute("data-theme") === "dark" ? "light" : "dark");
  });

  document.getElementById("closeWizardBtn").addEventListener("click", () => {
    document.getElementById("wizardModal").classList.add("hidden");
    if (!state.activeProfileId) openAuthGate();
  });
  document.getElementById("closeMissionBtn").addEventListener("click", () => {
    document.getElementById("questMissionModal").classList.add("hidden");
  });
  document.getElementById("toggleAiDrawerBtn").addEventListener("click", () => {
    document.getElementById("aiHelperDrawer").classList.toggle("hidden");
  });
  document.getElementById("closeAiDrawerBtn").addEventListener("click", () => {
    document.getElementById("aiHelperDrawer").classList.add("hidden");
  });
  document.getElementById("closeGapInsightsBtn").addEventListener("click", () => {
    document.getElementById("gapInsightsModal").classList.add("hidden");
  });
  document.getElementById("gapInsightsDoneBtn").addEventListener("click", () => {
    document.getElementById("gapInsightsModal").classList.add("hidden");
  });

  document.getElementById("skillSearchInput1").addEventListener("input", () => filterPicker(1));
  document.getElementById("skillSearchInput2").addEventListener("input", () => filterPicker(2));
  document.getElementById("wizardNextBtn").addEventListener("click", () => setWizardStep(2));
  document.getElementById("wizardBackBtn").addEventListener("click", () => setWizardStep(1));

  document.getElementById("addKnownSkillBtn").addEventListener("click", () => {
    const id = Number(document.getElementById("knownSkillSelect").value);
    const skill = state.skills.find(s => s.id === id);
    if (!skill || state.draftCurrentSkills.some(s => s.skillId === id)) return;
    state.draftCurrentSkills.push({
      skillId: id, name: skill.name, level: document.getElementById("knownSkillLevel").value, yearsExperience: 2
    });
    renderDraftChips();
  });

  document.getElementById("addTargetSkillBtn").addEventListener("click", () => {
    const id = Number(document.getElementById("targetSkillSelect").value);
    if (!id || state.draftTargetSkillIds.includes(id)) return;
    state.draftTargetSkillIds.push(id);
    renderDraftChips();
  });

  document.getElementById("loadDemoBtn").addEventListener("click", () => {
    const pick = (n) => state.skills.find(s => s.name.toLowerCase() === n.toLowerCase());
    const csharp = pick("C#"), dotnet = pick(".NET"), kotlin = pick("Kotlin"), pg = pick("PostgreSQL");
    document.getElementById("learnerName").value = "Deniz";
    document.getElementById("goalType").value = "ROLE";
    document.getElementById("goalTitle").value = "Kotlin Backend Engineer";
    document.getElementById("experienceSummary").value = "3 years C# & .NET backend";
    state.draftCurrentSkills = [
      ...(csharp ? [{ skillId: csharp.id, name: csharp.name, level: "ADVANCED", yearsExperience: 3 }] : []),
      ...(dotnet ? [{ skillId: dotnet.id, name: dotnet.name, level: "INTERMEDIATE", yearsExperience: 3 }] : [])
    ];
    state.draftTargetSkillIds = [kotlin, pg].filter(Boolean).map(s => s.id);
    renderDraftChips();
    showToast("Demo loaded — tap Next!");
  });

  document.getElementById("wizardConfirmBtn").addEventListener("click", async () => {
    const payload = {
      name: document.getElementById("learnerName").value || "Learner",
      experienceSummary: document.getElementById("experienceSummary").value,
      currentSkills: state.draftCurrentSkills,
      goal: {
        title: document.getElementById("goalTitle").value || "My Learning Goal",
        type: document.getElementById("goalType").value,
        targetSkillIds: state.draftTargetSkillIds
      }
    };
    const saved = state.editingProfileId
      ? await api(`/api/profiles/${state.editingProfileId}`, { method: "PUT", body: JSON.stringify(payload) })
      : await api("/api/profiles", { method: "POST", body: JSON.stringify(payload) });

    document.getElementById("wizardModal").classList.add("hidden");
    await loadProfiles(saved.id);
    await refreshGapsAndPath(true);
    switchAppTab("learn");
    showToast("Path ready!");
    if (state.llmEnabled) await runGapInsightsPopup();
  });

  document.getElementById("addCustomQuestBtn").addEventListener("click", async () => {
    const input = document.getElementById("customQuestInput");
    const val = input.value.trim();
    if (!val || !state.activeProfileId) return;
    await api(`/api/profiles/${state.activeProfileId}/gaps/adjust`, {
      method: "POST",
      body: JSON.stringify({ addSkills: [val] })
    });
    input.value = "";
    await refreshGapsAndPath(true);
    showToast(`Added ${val}`);
  });

  document.getElementById("confirmReplanBtn").addEventListener("click", async () => {
    const newTitle = document.getElementById("replanGoalInput").value.trim();
    const profile = state.profiles.find(p => p.id === state.activeProfileId);
    if (!profile) return;
    await api(`/api/profiles/${state.activeProfileId}/path/replan`, {
      method: "POST",
      body: JSON.stringify({
        newGoal: newTitle ? {
          title: newTitle, type: profile.goal.type,
          targetSkillIds: profile.goal.targetSkillIds, customSkills: profile.goal.customSkills
        } : null
      })
    });
    document.getElementById("replanGoalInput").value = "";
    await loadProfiles(state.activeProfileId);
    showToast("Goal updated!");
  });

  document.getElementById("rebuildPathBtn").addEventListener("click", async () => {
    await refreshGapsAndPath(true);
    showToast("Path rebuilt");
  });

  document.getElementById("extractSkillsBtn").addEventListener("click", async () => {
    const fileInput = document.getElementById("cvFileInput");
    const raw = document.getElementById("cvTextInput").value.trim();
    try {
      const draft = await withAiMachine("EXTRACTING SKILLS FROM CV...", async () => {
        if (fileInput.files && fileInput.files.length > 0) {
          const fd = new FormData();
          fd.append("file", fileInput.files[0]);
          const res = await fetch("/api/agent/extract-cv", { method: "POST", body: fd });
          const data = await res.json();
          if (!res.ok) throw new Error(data.error || "Upload failed");
          return data;
        }
        if (raw.startsWith("http://") || raw.startsWith("https://")) {
          return api("/api/agent/extract-skills", { method: "POST", body: JSON.stringify({ websiteUrl: raw }) });
        }
        if (raw) {
          return api("/api/agent/extract-skills", { method: "POST", body: JSON.stringify({ cvText: raw }) });
        }
        throw new Error("Upload a file or paste CV text / URL");
      });
      if (draft.experienceSummary) document.getElementById("experienceSummary").value = draft.experienceSummary;
      draft.skills.forEach(s => {
        if (!state.draftCurrentSkills.some(x => x.name.toLowerCase() === s.name.toLowerCase())) {
          state.draftCurrentSkills.push(s);
        }
      });
      renderDraftChips();
      showAiNotification("✨ Skills Extracted", `Found ${draft.skills.length} skill(s).`, draft.fallbackUsed);
    } catch (err) {
      showToast(err.message);
    }
  });

  document.getElementById("aiGapInsightsBtn").addEventListener("click", runGapInsightsPopup);
  document.getElementById("aiRefineRoadmapBtn").addEventListener("click", async () => {
    if (!state.activeProfileId) return;
    try {
      const resp = await withAiMachine("TUNING YOUR LEARNING PATH...", () =>
        api(`/api/agent/roadmap/${state.activeProfileId}`, { method: "POST" })
      );
      state.currentPathResponse = resp.updatedPath;
      renderAll();
      showAiNotification("✨ Path Tuned", resp.summary, resp.fallbackUsed);
    } catch (err) {
      showAiNotification("Error", err.message, true);
    }
  });

  document.getElementById("teachMeBtn").addEventListener("click", () => runTeachMe(null));
  document.getElementById("splitSubTopicsBtn").addEventListener("click", runSplitSubTopics);
  document.getElementById("askTutorBtn").addEventListener("click", () => {
    const q = document.getElementById("tutorQuestionInput").value.trim();
    if (q) runTeachMe(q);
  });
  document.getElementById("tutorQuestionInput").addEventListener("keydown", (e) => {
    if (e.key === "Enter") {
      e.preventDefault();
      const q = e.target.value.trim();
      if (q) runTeachMe(q);
    }
  });
  document.getElementById("pgRunBtn").addEventListener("click", runPlaygroundEvaluate);
  document.getElementById("pgResetBtn").addEventListener("click", () => {
    const ctx = state.activeModalContext;
    if (ctx) document.getElementById("playgroundEditor").value = `${ctx.topic.example}\n\n// TODO: ${ctx.topic.practiceTask}\n`;
  });
  document.getElementById("generateQuizBtn").addEventListener("click", runGenerateQuiz);
  document.getElementById("askCoachBtn").addEventListener("click", askCoach);
  document.getElementById("coachQuestionInput").addEventListener("keydown", (e) => {
    if (e.key === "Enter") {
      e.preventDefault();
      askCoach();
    }
  });
}

function applyAgentStatus(agentStatus) {
  state.llmEnabled = Boolean(agentStatus?.enabled);
  state.llmMode = agentStatus?.mode || (state.llmEnabled ? "OK" : "NO_LLM");
  state.llmProvider = agentStatus?.provider || "deepseek";
  state.llmModel = agentStatus?.model || "deepseek-chat";

  document.querySelectorAll(".llm-only").forEach(el => {
    el.classList.toggle("hidden", !state.llmEnabled);
  });
  document.getElementById("coachModelBadge").textContent = `${state.llmProvider} · ${state.llmModel}`;

  document.getElementById("modeBtnNoLlm")?.classList.toggle("active", state.llmMode === "NO_LLM");
  document.getElementById("modeBtnBrokenLlm")?.classList.toggle("active", state.llmMode === "BROKEN");
  document.getElementById("modeBtnOkLlm")?.classList.toggle("active", state.llmMode === "OK");

  if (!state.llmEnabled && state.activeTab === "coach") {
    window.switchAppTab("learn");
  }
}

window.setLlmTestMode = async (mode) => {
  try {
    const status = await api("/api/agent/mode", {
      method: "POST",
      body: JSON.stringify({ mode })
    });
    applyAgentStatus(status);
    const label = mode === "NO_LLM"
      ? "No LLM (offline mode)"
      : mode === "BROKEN"
        ? "Broken LLM (garbage / timeout fallback test)"
        : (status.enabled ? "OK LLM (live AI active)" : "OK LLM (no API key — offline fallback)");
    showToast(`Mode: ${label}`);
  } catch (err) {
    showToast(err.message);
  }
};

async function init() {
  const [skills, agentStatus] = await Promise.all([
    api("/api/skills"),
    api("/api/agent/status").catch(() => ({ enabled: false, mode: "NO_LLM" }))
  ]);
  state.skills = skills;
  applyAgentStatus(agentStatus);
  populateSkillPickers();
  bindEvents();
  await loadProfiles();
}

init().catch(err => showToast(err.message));
