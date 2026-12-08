const state = {
  skills: [],
  profiles: [],
  activeProfileId: null,
  editingProfileId: null,
  wizardStep: 1,
  draftCurrentSkills: [],
  draftTargetSkillIds: [],
  currentGaps: null,
  currentPathResponse: null,
  subTreeTarget: null,
  collapsedModules: new Set(),
  expandedNodes: new Set(), // `${stepId}::${topicId}` expanded inline on same screen
  contextTarget: null,
  activeModalContext: null, // { step, topic, parentTopicId }
  showExcluded: false,
  llmEnabled: false,
  llmProvider: "deepseek",
  llmModel: "deepseek-chat"
};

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
  window.__toastTimer = setTimeout(() => el.classList.add("hidden"), 3000);
}

function escapeHtml(str) {
  return String(str ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

function similarityBand(score) {
  if (score >= 0.65) return { cls: "high", label: "Close Match" };
  if (score >= 0.35) return { cls: "med", label: "Related" };
  return { cls: "low", label: "New Territory" };
}

/* ---------- Floating AI Compute Popup & AI Notifications ---------- */
async function withAiMachine(operationName, asyncFn) {
  const popup = document.getElementById("aiComputePopup");
  const label = document.getElementById("aiOpLabel");

  if (state.llmEnabled) {
    label.textContent = operationName;
    popup.classList.remove("hidden");
  }
  try {
    return await asyncFn();
  } finally {
    popup.classList.add("hidden");
  }
}

function showAiNotification(title, message, isFallback = false) {
  const area = document.getElementById("aiNotificationArea");
  const card = document.createElement("div");
  card.className = `ai-notify-card ${isFallback ? "fallback" : ""}`;
  card.innerHTML = `
    <div class="ai-notify-head">
      <strong>${escapeHtml(title)}</strong>
      <button class="btn-close" type="button">✕</button>
    </div>
    <div>${escapeHtml(message)}</div>
  `;
  card.querySelector(".btn-close").onclick = () => card.remove();
  area.appendChild(card);
  setTimeout(() => card.remove(), 7000);
}

/* ---------- Unified Skill Pickers & Autocomplete ---------- */
function populateSkillPickers() {
  const categories = [...new Set(state.skills.map(s => s.category || "general"))].sort();
  const catOpts = `<option value="all">All Categories</option>` +
    categories.map(c => `<option value="${c}">${c}</option>`).join("");
  document.getElementById("skillCategoryFilter1").innerHTML = catOpts;
  document.getElementById("skillCategoryFilter2").innerHTML = catOpts;
  document.getElementById("skillAutocompleteList").innerHTML = state.skills
    .slice()
    .sort((a, b) => a.name.localeCompare(b.name))
    .map(s => `<option value="${escapeHtml(s.name)}">${escapeHtml(s.category)}</option>`)
    .join("");
  filterPicker(1);
  filterPicker(2);
}

function filterPicker(stepNum) {
  const q = document.getElementById(`skillSearchInput${stepNum}`).value.trim().toLowerCase();
  const cat = document.getElementById(`skillCategoryFilter${stepNum}`).value;
  const sel = document.getElementById(stepNum === 1 ? "knownSkillSelect" : "targetSkillSelect");
  const filtered = state.skills
    .filter(s => (cat === "all" || s.category === cat) && (!q || s.name.toLowerCase().includes(q)))
    .sort((a, b) => a.name.localeCompare(b.name));

  sel.innerHTML = filtered.map(s => {
    const parent = s.parentName ? ` ← ${s.parentName}` : "";
    return `<option value="${s.id}">${escapeHtml(s.name)}${escapeHtml(parent)} [${s.category}]</option>`;
  }).join("") || `<option value="">No matching skills</option>`;
}

function renderDraftChips() {
  const cur = document.getElementById("currentSkillsList");
  cur.innerHTML = state.draftCurrentSkills.map((s, idx) => `
    <span class="chip">
      ${escapeHtml(s.name)} · ${s.level.toLowerCase()} (${s.yearsExperience}y)
      <button type="button" onclick="removeDraftCurrent(${idx})">×</button>
    </span>
  `).join("") || `<span class="muted">No known skills added yet</span>`;

  const tgt = document.getElementById("targetSkillsList");
  tgt.innerHTML = state.draftTargetSkillIds.map(id => {
    const skill = state.skills.find(s => s.id === id);
    return `
      <span class="chip">
        ${escapeHtml(skill ? skill.name : id)}
        <button type="button" onclick="removeDraftTarget(${id})">×</button>
      </span>
    `;
  }).join("") || `<span class="muted">Pick target stacks</span>`;

  renderWizardConfirmation();
}

function renderWizardConfirmation() {
  const box = document.getElementById("wizardConfirmSummary");
  if (!box) return;
  const known = state.draftCurrentSkills.map(s => s.name).join(", ") || "None";
  const targets = state.draftTargetSkillIds
    .map(id => state.skills.find(s => s.id === id)?.name)
    .filter(Boolean)
    .join(", ") || "None selected";
  box.innerHTML = `
    <strong>Ready to Build Path?</strong>
    <p class="muted"><strong>Known:</strong> ${escapeHtml(known)}</p>
    <p class="muted"><strong>Targets:</strong> ${escapeHtml(targets)}</p>
  `;
}

window.removeDraftCurrent = (idx) => { state.draftCurrentSkills.splice(idx, 1); renderDraftChips(); };
window.removeDraftTarget = (id) => { state.draftTargetSkillIds = state.draftTargetSkillIds.filter(x => x !== id); renderDraftChips(); };

/* ---------- 2-Step Onboarding Wizard ---------- */
function setWizardStep(step) {
  state.wizardStep = step;
  const s1 = document.getElementById("wizardStep1");
  const s2 = document.getElementById("wizardStep2");
  const backBtn = document.getElementById("wizardBackBtn");
  const nextBtn = document.getElementById("wizardNextBtn");
  const confirmBtn = document.getElementById("wizardConfirmBtn");

  if (step === 1) {
    document.getElementById("wizardStepBadge").textContent = "STEP 1 OF 2";
    document.getElementById("wizardTitle").textContent = "Who Are You? — Known Skills";
    document.getElementById("wizardSubtitle").textContent = "First, add what you already know.";
    s1.classList.remove("hidden"); s2.classList.add("hidden");
    backBtn.classList.add("hidden"); nextBtn.classList.remove("hidden"); confirmBtn.classList.add("hidden");
  } else {
    document.getElementById("wizardStepBadge").textContent = "STEP 2 OF 2";
    document.getElementById("wizardTitle").textContent = "Where Are You Going? — Targets";
    document.getElementById("wizardSubtitle").textContent = "Pick your target stacks and confirm to build your SkillPath.";
    s1.classList.add("hidden"); s2.classList.remove("hidden");
    backBtn.classList.remove("hidden"); nextBtn.classList.add("hidden"); confirmBtn.classList.remove("hidden");
    renderWizardConfirmation();
  }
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
  renderDraftChips();
  setWizardStep(1);
}

/* ---------- Profile & Auth Gate (1 User = 1 Profile) ---------- */
function openAuthGate() {
  const modal = document.getElementById("authGateModal");
  const box = document.getElementById("existingUsersBox");
  const list = document.getElementById("existingUsersList");

  if (state.profiles.length > 0) {
    box.classList.remove("hidden");
    list.innerHTML = state.profiles.map(p => `
      <button class="user-pick-btn" type="button" onclick="signInAs('${p.id}')">
        <span>${escapeHtml(p.name)}</span>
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
  document.getElementById("profileMenuBtn").textContent = "User ▾";
  document.getElementById("hudGoalTitle").textContent = "Goal: —";
  document.getElementById("questTiers").innerHTML = "";
  document.getElementById("questConnectors").innerHTML = "";
  document.getElementById("bridgeStrip").classList.add("hidden");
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
  state.subTreeTarget = null;
  const profile = state.profiles.find(p => p.id === profileId);
  document.getElementById("profileMenuBtn").textContent = `${profile?.name || "User"} ▾`;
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
  renderHud(pathResp);
  renderBridges(gaps);
  renderCurrentView();
}

/* ---------- Topic DAG & Progress ---------- */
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
    example: `// Hands-on ${step.skillName} starter`,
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

function computeProgressSummary(steps) {
  let total = 0;
  let done = 0;
  let firstNext = null;
  const stepDoneMap = new Map(steps.map(s => [s.skillName, s.status === "DONE" || s.status === "SKIPPED"]));

  for (const step of steps) {
    const topics = getUnitTopics(step);
    const completedSet = new Set(step.completedSubTopics || []);
    const prereqUnitsMet = (step.prerequisiteNames || []).every(p => stepDoneMap.get(p) === true);

    for (const topic of topics) {
      total++;
      const isDone = step.status === "DONE" || completedSet.has(topic.title);
      if (isDone) done++;
      else if (!firstNext) {
        const depsDone = (topic.dependsOn || []).every(depId => {
          const depTopic = topics.find(x => x.id === depId);
          return depTopic && (step.status === "DONE" || completedSet.has(depTopic.title));
        });
        if (prereqUnitsMet && depsDone) {
          firstNext = { stepId: step.id, topicId: topic.id };
        }
      }
    }
  }
  const percent = total === 0 ? 100 : Math.round((done * 100) / total);
  return { total, done, pts: done * 25, percent, firstNext };
}

/* ---------- HUD & Bridges ---------- */
function renderHud(pathResp) {
  const { path } = pathResp;
  const prog = computeProgressSummary(path.steps);

  document.getElementById("hudGoalTitle").textContent = `Goal: ${path.goalTitle}`;
  document.getElementById("hudPts").textContent = `${prog.pts} PTS · ${prog.percent}%`;
  document.getElementById("hudCounts").textContent = `${prog.done} / ${prog.total} Topics`;
  document.getElementById("hudProgressFill").style.width = `${prog.percent}%`;

  const nextBtn = document.getElementById("nextQuestBtn");
  if (prog.firstNext) {
    nextBtn.disabled = false;
    nextBtn.onclick = () => openTopicDetail(prog.firstNext.stepId, prog.firstNext.topicId);
  } else {
    nextBtn.disabled = true;
  }

  document.getElementById("changeLogList").innerHTML =
    (path.changeLog || []).slice().reverse().map(e => `<li>${escapeHtml(e)}</li>`).join("");
}

function renderBridges(gaps) {
  const strip = document.getElementById("bridgeStrip");
  const bridges = gaps?.bridgeRecommendations || [];
  if (bridges.length === 0) {
    strip.classList.add("hidden");
    strip.innerHTML = "";
    return;
  }
  strip.classList.remove("hidden");
  strip.innerHTML = bridges.map(b => `
    <div class="bridge-card" title="${escapeHtml(b.reason)}">
      <strong>${escapeHtml(b.skillName)}</strong>
      <span>replaces ${escapeHtml(b.replacesOrFrom)}</span>
      <div><button class="btn btn-emerald btn-sm" onclick="addSuggestedGapSkill('${escapeHtml(b.skillName)}')">+ Add Module</button></div>
    </div>
  `).join("");
}

/* ---------- View Switching: Main Map vs Sub-Topic Tree ---------- */
function renderCurrentView() {
  const mainView = document.getElementById("mainMapView");
  const subView = document.getElementById("subTreeView");

  if (state.subTreeTarget) {
    mainView.classList.add("hidden");
    subView.classList.remove("hidden");
    renderSubTreeView();
  } else {
    subView.classList.add("hidden");
    mainView.classList.remove("hidden");
    renderMainMap();
  }
}

function renderMainMap() {
  const container = document.getElementById("questTiers");
  const steps = state.currentPathResponse?.path?.steps || [];
  const gaps = state.currentGaps;

  if (steps.length === 0) {
    container.innerHTML = `<p class="muted" style="text-align:center">No missing skills found! Edit targets or add a custom skill.</p>`;
    document.getElementById("questConnectors").innerHTML = "";
    return;
  }

  const prog = computeProgressSummary(steps);
  const stepDoneMap = new Map(steps.map(s => [s.skillName, s.status === "DONE" || s.status === "SKIPPED"]));

  container.innerHTML = steps.map((step, unitIdx) => {
    const band = similarityBand(step.similarityScore);
    const topics = getUnitTopics(step);
    const completedSet = new Set(step.completedSubTopics || []);
    const prereqUnitsMet = (step.prerequisiteNames || []).every(p => stepDoneMap.get(p) === true);
    const depths = computeTopicDepths(topics);

    const rowsMap = new Map();
    topics.forEach(t => {
      const d = depths.get(t.id) || 0;
      if (!rowsMap.has(d)) rowsMap.set(d, []);
      rowsMap.get(d).push(t);
    });

    const unitDoneCount = step.status === "DONE"
      ? topics.length
      : topics.filter(t => completedSet.has(t.title)).length;

    const rowsHtml = [...rowsMap.keys()].sort((a, b) => a - b).map(depth => {
      const clusters = rowsMap.get(depth).map((topic, idxInRow) => {
        const key = `${step.id}::${topic.id}`;
        const isDone = step.status === "DONE" || completedSet.has(topic.title);
        const depsDone = (topic.dependsOn || []).every(depId => {
          const depTopic = topics.find(x => x.id === depId);
          return depTopic && (step.status === "DONE" || completedSet.has(depTopic.title));
        });
        const isUnlocked = prereqUnitsMet && depsDone;
        const isNext = prog.firstNext && prog.firstNext.stepId === step.id && prog.firstNext.topicId === topic.id;

        let stateCls = `sim-${band.cls}`;
        let icon = topic.id.replace("t", "");
        if (isDone) { stateCls = "is-done"; icon = "✓"; }
        else if (isNext) { stateCls = "is-next"; icon = "▶"; }
        else if (!isUnlocked) { stateCls = "is-locked"; icon = "🔒"; }
        else if (idxInRow % 2 === 1) { icon = "&lt;/&gt;"; }

        const depIdsAttr = (topic.dependsOn || []).map(d => `${step.id}::${d}`).join(",");

        // Expand sub-topics vertically BELOW the parent node (between tiers) with SVG connectors
        const children = topic.children || [];
        const isExpanded = children.length > 0 && state.expandedNodes.has(key);
        const subCountHint = children.length > 0
          ? `<div class="node-subcount">${isExpanded ? "▾" : "▸"} ${children.length} sub-nodes</div>`
          : "";

        let inlineSubHtml = "";
        if (isExpanded) {
          const chDepths = computeTopicDepths(children);
          const chRows = new Map();
          children.forEach(c => {
            const cd = chDepths.get(c.id) || 0;
            if (!chRows.has(cd)) chRows.set(cd, []);
            chRows.get(cd).push(c);
          });
          inlineSubHtml = `
            <div class="inline-subnodes">
              ${[...chRows.keys()].sort((a, b) => a - b).map(cd => `
                <div class="inline-subrow">
                  ${chRows.get(cd).map((ch, cIdx) => {
                    const chDone = step.status === "DONE" || completedSet.has(ch.title);
                    const chUnlocked = isUnlocked && (ch.dependsOn || []).every(depId => {
                      const dep = children.find(x => x.id === depId);
                      return dep && (step.status === "DONE" || completedSet.has(dep.title));
                    });
                    let chCls = "";
                    let chIcon = `${cIdx + 1}`;
                    if (chDone) { chCls = "is-done"; chIcon = "✓"; }
                    else if (!chUnlocked) { chCls = "is-locked"; chIcon = "🔒"; }
                    else if (cd === 0) { chCls = "is-next"; chIcon = "▶"; }

                    const subKey = `${key}::sub::${ch.id}`;
                    const subDeps = (ch.dependsOn && ch.dependsOn.length > 0)
                      ? ch.dependsOn.map(d => `${key}::sub::${d}`).join(",")
                      : key; // root sub-nodes connect directly from parent node!

                    return `
                      <div class="subnode-anchor"
                           data-node-key="${subKey}"
                           data-deps="${subDeps}"
                           onclick="openSubTopicDetail('${step.id}', '${topic.id}', '${ch.id}')">
                        <div class="subnode-circle ${chCls}">${chIcon}</div>
                        <div class="subnode-label">${escapeHtml(ch.id)} ${escapeHtml(ch.title)}</div>
                      </div>
                    `;
                  }).join("")}
                </div>
              `).join("")}
            </div>
          `;
        }

        return `
          <div class="node-cluster" data-node-key="${key}" data-deps="${depIdsAttr}">
            <div class="node-anchor"
                 onclick="handleNodeClick('${step.id}', '${topic.id}')"
                 oncontextmenu="openNodeContextMenu(event, '${step.id}', '${topic.id}')">
              <div class="node-circle ${stateCls}">${icon}</div>
              <div>
                <div class="node-label">${topic.id.replace("t", "")}. ${escapeHtml(topic.title)}</div>
                ${subCountHint}
              </div>
            </div>
            ${inlineSubHtml}
          </div>
        `;
      }).join("");
      return `<div class="dag-level-row">${clusters}</div>`;
    }).join("");

    const isCollapsed = state.collapsedModules.has(step.id);
    return `
      <section class="unit-block">
        <button class="module-pill-btn sim-${band.cls}" type="button" onclick="toggleModuleFold('${step.id}')">
          <span>${isCollapsed ? "▸" : "▾"}</span>
          <span>MODULE ${unitIdx + 1} · ${escapeHtml(step.skillName)} · ${Math.round(step.similarityScore * 100)}% match · ${unitDoneCount}/${topics.length} topics</span>
        </button>
        <div class="dag-levels ${isCollapsed ? "hidden" : ""}">${rowsHtml}</div>
      </section>
    `;
  }).join("");

  const excluded = (gaps?.missingSkills || []).filter(g => g.excluded);
  document.getElementById("toggleExcludedBtn").textContent = `Excluded (${excluded.length})`;
  const exBar = document.getElementById("excludedDrawer");
  if (state.showExcluded && excluded.length > 0) {
    exBar.classList.remove("hidden");
    exBar.innerHTML = `<span class="muted">Excluded:</span>` + excluded.map(g => `
      <span class="chip">${escapeHtml(g.name)}
        <button type="button" onclick="restoreGap('${g.key}')" title="Restore">↺</button>
      </span>
    `).join("");
  } else {
    exBar.classList.add("hidden");
  }

  requestAnimationFrame(() => drawDagConnectors("questCanvas", "questConnectors"));
}

window.toggleModuleFold = (stepId) => {
  if (state.collapsedModules.has(stepId)) state.collapsedModules.delete(stepId);
  else state.collapsedModules.add(stepId);
  renderCurrentView();
};

window.handleNodeClick = (stepId, topicId) => {
  const step = state.currentPathResponse?.path?.steps?.find(s => s.id === stepId);
  const topic = step ? getUnitTopics(step).find(t => t.id === topicId) : null;
  if (topic && topic.children && topic.children.length > 0) {
    const key = `${stepId}::${topicId}`;
    if (state.expandedNodes.has(key)) state.expandedNodes.delete(key);
    else state.expandedNodes.add(key);
    renderCurrentView();
  } else {
    openTopicDetail(stepId, topicId);
  }
};

window.openNodeContextMenu = (event, stepId, topicId) => {
  event.preventDefault();
  state.contextTarget = { stepId, topicId };
  const step = state.currentPathResponse?.path?.steps?.find(s => s.id === stepId);
  const topics = step ? getUnitTopics(step) : [];
  const topic = topics.find(t => t.id === topicId);
  const unlocked = step && topic ? isTopicUnlocked(step, topic, topics) : false;
  const toggleBtn = document.getElementById("ctxToggleDoneBtn");
  toggleBtn.disabled = !unlocked;
  toggleBtn.textContent = unlocked ? "✓ Durumu Değiştir" : "🔒 Kilitli (Önkoşul Gerekli)";

  const menu = document.getElementById("nodeContextMenu");
  menu.style.left = `${Math.min(event.clientX, window.innerWidth - 220)}px`;
  menu.style.top = `${Math.min(event.clientY, window.innerHeight - 150)}px`;
  menu.classList.remove("hidden");
};

window.openSubTree = (stepId, topicId) => {
  const step = state.currentPathResponse?.path?.steps?.find(s => s.id === stepId);
  const topic = step ? getUnitTopics(step).find(t => t.id === topicId) : null;
  if (!topic || !topic.children || topic.children.length === 0) {
    return openTopicDetail(stepId, topicId);
  }
  state.subTreeTarget = { stepId, topicId };
  renderCurrentView();
};

function renderSubTreeView() {
  const { stepId, topicId } = state.subTreeTarget;
  const steps = state.currentPathResponse?.path?.steps || [];
  const stepIndex = steps.findIndex(s => s.id === stepId);
  const step = steps[stepIndex];
  if (!step) { state.subTreeTarget = null; return renderCurrentView(); }

  const parentTopic = getUnitTopics(step).find(t => t.id === topicId);
  const children = parentTopic?.children || [];
  const completedSet = new Set(step.completedSubTopics || []);
  const doneCount = children.filter(c => completedSet.has(c.title)).length;

  document.getElementById("subTreeBreadcrumb").textContent =
    `MODULE ${stepIndex + 1}: ${step.skillName}  /  ${parentTopic.title}  /  Sub-Topic Tree (${children.length} Topics)`;
  document.getElementById("subTreeBanner").textContent =
    `SUB-TREE · ${parentTopic.title} · ${Math.round(step.similarityScore * 100)}% match · ${doneCount}/${children.length} sub-topics`;

  const depths = computeTopicDepths(children);
  const rowsMap = new Map();
  children.forEach(c => {
    const d = depths.get(c.id) || 0;
    if (!rowsMap.has(d)) rowsMap.set(d, []);
    rowsMap.get(d).push(c);
  });

  const dagEl = document.getElementById("subTreeDag");
  dagEl.innerHTML = [...rowsMap.keys()].sort((a, b) => a - b).map(depth => {
    const row = rowsMap.get(depth).map((sub, idx) => {
      const isDone = completedSet.has(sub.title);
      const depsDone = (sub.dependsOn || []).every(depId => {
        const dep = children.find(x => x.id === depId);
        return dep && completedSet.has(dep.title);
      });
      let cls = "sim-high";
      let icon = "&lt;/&gt;";
      if (isDone) { cls = "is-done"; icon = "✓"; }
      else if (depsDone && idx === 0) { cls = "is-next"; icon = "▶"; }
      else if (!depsDone) { cls = "is-locked"; icon = "🔒"; }

      const key = `${step.id}::sub::${sub.id}`;
      const depsAttr = (sub.dependsOn || []).map(d => `${step.id}::sub::${d}`).join(",");

      return `
        <div class="node-cluster" data-node-key="${key}" data-deps="${depsAttr}">
          <div class="node-anchor" onclick="openSubTopicDetail('${step.id}', '${topicId}', '${sub.id}')">
            <div class="node-circle ${cls}">${icon}</div>
            <div class="node-label">${escapeHtml(sub.id)} ${escapeHtml(sub.title)}</div>
          </div>
        </div>
      `;
    }).join("");
    return `<div class="dag-level-row">${row}</div>`;
  }).join("");

  requestAnimationFrame(() => drawDagConnectors("subTreeView", "subTreeConnectors"));
}

function drawDagConnectors(containerId, svgId) {
  const container = document.getElementById(containerId);
  const svg = document.getElementById(svgId);
  if (!container || !svg) return;
  const parentCard = svg.parentElement;
  const rect = parentCard.getBoundingClientRect();
  svg.setAttribute("viewBox", `0 0 ${rect.width} ${rect.height}`);

  const circlesByKey = new Map();
  parentCard.querySelectorAll("[data-node-key]").forEach(el => {
    const key = el.getAttribute("data-node-key");
    const circle = el.querySelector(":scope > .node-anchor > .node-circle, :scope > .subnode-circle");
    if (key && circle) circlesByKey.set(key, circle);
  });

  const paths = [];
  parentCard.querySelectorAll("[data-node-key]").forEach(el => {
    const childKey = el.getAttribute("data-node-key");
    const depsAttr = el.getAttribute("data-deps") || "";
    const childEl = circlesByKey.get(childKey);
    if (!childEl || !depsAttr) return;

    depsAttr.split(",").filter(Boolean).forEach(pKey => {
      // If parent node is expanded with inline sub-nodes and child is a next-tier main node,
      // connect from the bottom-most sub-node(s) of that parent so sub-nodes sit cleanly between the 2 nodes!
      let parentEls = [];
      if (!childKey.includes("::sub::") && state.expandedNodes.has(pKey)) {
        const subLeaves = [...parentCard.querySelectorAll(`[data-node-key^="${pKey}::sub::"]`)]
          .map(subEl => circlesByKey.get(subEl.getAttribute("data-node-key")))
          .filter(Boolean);
        if (subLeaves.length > 0) {
          const maxBottom = Math.max(...subLeaves.map(c => c.getBoundingClientRect().bottom));
          parentEls = subLeaves.filter(c => Math.abs(c.getBoundingClientRect().bottom - maxBottom) < 25);
        }
      }
      if (parentEls.length === 0) {
        const directParent = circlesByKey.get(pKey);
        if (directParent) parentEls = [directParent];
      }

      parentEls.forEach(parentEl => {
        const pRect = parentEl.getBoundingClientRect();
        const cRect = childEl.getBoundingClientRect();

        const x1 = pRect.left - rect.left + pRect.width / 2;
        const y1 = pRect.bottom - rect.top;
        const x2 = cRect.left - rect.left + cRect.width / 2;
        const y2 = cRect.top - rect.top;
        const midY = (y1 + y2) / 2;

        const isDone = parentEl.classList.contains("is-done");
        const stroke = isDone ? "#14b87a" : "#3b4a66";
        paths.push(`<path d="M ${x1} ${y1} C ${x1} ${midY}, ${x2} ${midY}, ${x2} ${y2}"
          fill="none" stroke="${stroke}" stroke-width="2.5" />`);
      });
    });
  });
  svg.innerHTML = paths.join("");
}

/* ---------- Centered Topic Detail Modal (matches roadmap_detail.jpeg) ---------- */
window.openTopicDetail = (stepId, topicId) => {
  const step = state.currentPathResponse?.path?.steps?.find(s => s.id === stepId);
  if (!step) return;
  const topics = getUnitTopics(step);
  const topic = topics.find(t => t.id === topicId) || topics[0];
  renderTopicModal(step, topic, topics, null);
};

window.openSubTopicDetail = (stepId, parentTopicId, subId) => {
  const step = state.currentPathResponse?.path?.steps?.find(s => s.id === stepId);
  if (!step) return;
  const parent = getUnitTopics(step).find(t => t.id === parentTopicId);
  const sub = parent?.children?.find(c => c.id === subId);
  if (!sub) return;
  renderTopicModal(step, sub, parent.children, parentTopicId);
};

const CODING_CATEGORIES = new Set(["language", "backend", "frontend", "database", "mobile", "devops", "ai", "testing", "custom", "data"]);

window.switchTopicTab = (tabName) => {
  ["lesson", "playground", "quiz"].forEach(name => {
    const cap = name.charAt(0).toUpperCase() + name.slice(1);
    document.getElementById(`tab${cap}Btn`).classList.toggle("active", name === tabName);
    document.getElementById(`tabPanel${cap}`).classList.toggle("hidden", name !== tabName);
  });
};

function renderTopicModal(step, topic, siblingList, parentTopicId) {
  state.activeModalContext = { step, topic, parentTopicId };
  const completedSet = new Set(step.completedSubTopics || []);
  const isDone = step.status === "DONE" || completedSet.has(topic.title);
  const parentTopics = getUnitTopics(step);
  const parentTopic = parentTopicId ? parentTopics.find(t => t.id === parentTopicId) : null;
  const unlocked = parentTopic
    ? isTopicUnlocked(step, parentTopic, parentTopics) && isTopicUnlocked(step, topic, siblingList)
    : isTopicUnlocked(step, topic, siblingList);
  const band = similarityBand(step.similarityScore);

  document.getElementById("missionBadge").textContent = `${step.skillName} · ${topic.id.toUpperCase()}`;
  document.getElementById("missionCategory").textContent = step.category;
  document.getElementById("missionTitle").textContent = topic.title;
  document.getElementById("missionMatchPill").textContent = `${Math.round(step.similarityScore * 100)}% ${band.label}`;
  document.getElementById("missionReason").textContent = step.similarityReason;

  const depTitles = (topic.dependsOn || [])
    .map(d => siblingList.find(x => x.id === d)?.title)
    .filter(Boolean);
  document.getElementById("missionPrereqs").textContent = depTitles.length
    ? `Prerequisite: ${depTitles.join(", ")}`
    : `Entry Topic for ${step.skillName}`;

  document.getElementById("missionExplanation").textContent = topic.explanation;
  document.getElementById("missionCode").textContent = topic.example;
  document.getElementById("missionExercise").textContent = topic.practiceTask;

  // Show/hide Code Playground tab depending on whether skill is coding-related
  const isCoding = CODING_CATEGORIES.has((step.category || "").toLowerCase());
  document.getElementById("tabPlaygroundBtn").classList.toggle("hidden", !isCoding);
  document.getElementById("playgroundChallengeText").textContent = topic.practiceTask;
  document.getElementById("pgLangBadge").textContent = `${step.skillName} Playground`;
  document.getElementById("playgroundEditor").value = `${topic.example}\n\n// TODO: ${topic.practiceTask}\n`;
  document.getElementById("playgroundConsole").classList.add("hidden");
  document.getElementById("playgroundConsole").innerHTML = "";
  document.getElementById("teachOutput").classList.add("hidden");
  document.getElementById("teachOutput").innerHTML = "";
  document.getElementById("tutorQuestionInput").value = "";
  document.getElementById("quizContainer").innerHTML = "";
  switchTopicTab("lesson");

  let completeBtn;
  if (isDone) {
    completeBtn = `<button class="btn btn-ghost" onclick="toggleTopicDone('${step.id}', '${escapeHtml(topic.title)}', false)">Mark Incomplete</button>`;
  } else if (!unlocked) {
    completeBtn = `<button class="btn btn-ghost" disabled title="Complete prerequisites first">🔒 Locked — Complete Prerequisite First</button>`;
  } else {
    completeBtn = `<button class="btn btn-emerald" onclick="toggleTopicDone('${step.id}', '${escapeHtml(topic.title)}', true)">Mark as Completed (+25 PTS) ✓</button>`;
  }

  const aiBtn = state.llmEnabled && !parentTopicId
    ? `<button class="btn btn-violet" onclick="generateSubTree('${step.id}', '${topic.id}', '${escapeHtml(topic.title)}')">✨ Generate Sub-Topics with AI</button>`
    : "";

  document.getElementById("missionFooter").innerHTML = completeBtn + aiBtn;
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

  const updated = await api(`/api/profiles/${state.activeProfileId}/path/steps/${stepId}`, {
    method: "PATCH",
    body: JSON.stringify({ status: nextStatus, completedSubTopics: Array.from(set) })
  });
  state.currentPathResponse = updated;
  document.getElementById("questMissionModal").classList.add("hidden");
  renderHud(updated);
  renderCurrentView();
  showToast(markDone ? "Completed (+25 PTS)" : "Progress updated");
};

window.generateSubTree = async (stepId, topicId, topicTitle) => {
  document.getElementById("questMissionModal").classList.add("hidden");
  try {
    const resp = await withAiMachine(`GENERATING SUB-TREE FOR "${topicTitle.toUpperCase()}"...`, () =>
      api(`/api/agent/tutor/${state.activeProfileId}/${stepId}`, {
        method: "POST",
        body: JSON.stringify({ focusTopic: topicTitle, parentTopicId: topicId })
      })
    );
    if (resp.updatedPath) {
      state.currentPathResponse = resp.updatedPath;
      state.expandedNodes.add(`${stepId}::${topicId}`);
      renderHud(resp.updatedPath);
      renderCurrentView();
      showAiNotification(
        `✨ AI Sub-Topics (${resp.source})`,
        resp.summary || `Generated ${resp.subTopics.length} sub-topics for ${topicTitle}.`,
        resp.fallbackUsed
      );
    }
  } catch (err) {
    showToast(err.message);
  }
};

window.restoreGap = async (key) => {
  await api(`/api/profiles/${state.activeProfileId}/gaps/adjust`, {
    method: "POST",
    body: JSON.stringify({ restoreSkillKeys: [key] })
  });
  await refreshGapsAndPath(true);
  showToast("Restored to path");
};

window.addSuggestedGapSkill = async (skillName) => {
  await api(`/api/profiles/${state.activeProfileId}/gaps/adjust`, {
    method: "POST",
    body: JSON.stringify({ addSkills: [skillName] })
  });
  await refreshGapsAndPath(true);
  showToast(`Added '${skillName}' to Learning Path`);
};

/* ---------- Events ---------- */
function bindEvents() {
  window.addEventListener("resize", () => {
    if (state.subTreeTarget) drawDagConnectors("subTreeView", "subTreeConnectors");
    else drawDagConnectors("questCanvas", "questConnectors");
  });

  // Close dropdowns & context menu on outside click
  document.addEventListener("click", (e) => {
    if (!e.target.closest("#profileMenuWrap")) document.getElementById("profileMenu").classList.add("hidden");
    if (!e.target.closest("#toolsMenuWrap")) document.getElementById("toolsMenu").classList.add("hidden");
    if (!e.target.closest("#nodeContextMenu")) document.getElementById("nodeContextMenu").classList.add("hidden");
  });

  document.getElementById("profileMenuBtn").addEventListener("click", (e) => {
    e.stopPropagation();
    document.getElementById("profileMenu").classList.toggle("hidden");
  });
  document.getElementById("toolsMenuBtn").addEventListener("click", (e) => {
    e.stopPropagation();
    document.getElementById("toolsMenu").classList.toggle("hidden");
  });

  document.getElementById("ctxAiLearnBtn").addEventListener("click", () => {
    document.getElementById("nodeContextMenu").classList.add("hidden");
    if (!state.contextTarget) return;
    const { stepId, topicId } = state.contextTarget;
    const step = state.currentPathResponse?.path?.steps?.find(s => s.id === stepId);
    const topic = step ? getUnitTopics(step).find(t => t.id === topicId) : null;
    if (topic) generateSubTree(stepId, topicId, topic.title);
  });
  document.getElementById("ctxOpenDetailBtn").addEventListener("click", () => {
    document.getElementById("nodeContextMenu").classList.add("hidden");
    if (state.contextTarget) openTopicDetail(state.contextTarget.stepId, state.contextTarget.topicId);
  });
  document.getElementById("ctxToggleDoneBtn").addEventListener("click", () => {
    document.getElementById("nodeContextMenu").classList.add("hidden");
    if (!state.contextTarget) return;
    const { stepId, topicId } = state.contextTarget;
    const step = state.currentPathResponse?.path?.steps?.find(s => s.id === stepId);
    const topic = step ? getUnitTopics(step).find(t => t.id === topicId) : null;
    if (!topic) return;
    const isDone = (step.completedSubTopics || []).includes(topic.title);
    toggleTopicDone(stepId, topic.title, !isDone);
  });

  document.getElementById("backToPathBtn").addEventListener("click", () => {
    state.subTreeTarget = null;
    renderCurrentView();
  });

  document.getElementById("skillSearchInput1").addEventListener("input", () => filterPicker(1));
  document.getElementById("skillCategoryFilter1").addEventListener("change", () => filterPicker(1));
  document.getElementById("skillSearchInput2").addEventListener("input", () => filterPicker(2));
  document.getElementById("skillCategoryFilter2").addEventListener("change", () => filterPicker(2));

  document.getElementById("createAccountBtn").addEventListener("click", () => {
    document.getElementById("authGateModal").classList.add("hidden");
    openWizardModal(true);
  });

  document.getElementById("editProfileBtn").addEventListener("click", () => {
    document.getElementById("profileMenu").classList.add("hidden");
    openWizardModal(false);
  });

  document.getElementById("signOutBtn").addEventListener("click", () => {
    document.getElementById("profileMenu").classList.add("hidden");
    signOut();
  });

  document.getElementById("closeWizardBtn").addEventListener("click", () => {
    document.getElementById("wizardModal").classList.add("hidden");
    if (!state.activeProfileId) openAuthGate();
  });
  document.getElementById("closeMissionBtn").addEventListener("click", () => {
    document.getElementById("questMissionModal").classList.add("hidden");
  });

  document.getElementById("teachMeBtn").addEventListener("click", () => runTeachMe(null));
  document.getElementById("askTutorBtn").addEventListener("click", () => {
    const q = document.getElementById("tutorQuestionInput").value.trim();
    if (q) runTeachMe(q);
  });
  document.getElementById("pgRunBtn").addEventListener("click", runPlaygroundEvaluate);
  document.getElementById("pgResetBtn").addEventListener("click", () => {
    const ctx = state.activeModalContext;
    if (ctx) {
      document.getElementById("playgroundEditor").value = `${ctx.topic.example}\n\n// TODO: ${ctx.topic.practiceTask}\n`;
    }
  });
  document.getElementById("generateQuizBtn").addEventListener("click", runGenerateQuiz);

  document.getElementById("wizardNextBtn").addEventListener("click", () => setWizardStep(2));
  document.getElementById("wizardBackBtn").addEventListener("click", () => setWizardStep(1));

  document.getElementById("addKnownSkillBtn").addEventListener("click", () => {
    const id = Number(document.getElementById("knownSkillSelect").value);
    const skill = state.skills.find(s => s.id === id);
    if (!skill || state.draftCurrentSkills.some(s => s.skillId === id)) return;
    state.draftCurrentSkills.push({
      skillId: id,
      name: skill.name,
      level: document.getElementById("knownSkillLevel").value,
      yearsExperience: Number(document.getElementById("knownSkillYears").value) || 0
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
    const csharp = pick("C#");
    const dotnet = pick(".NET");
    const kotlin = pick("Kotlin");
    const pg = pick("PostgreSQL");

    document.getElementById("learnerName").value = "Deniz";
    document.getElementById("goalType").value = "ROLE";
    document.getElementById("goalTitle").value = "Kotlin Backend Engineer";
    document.getElementById("experienceSummary").value = "3 years building APIs in C# and .NET.";
    state.draftCurrentSkills = [
      ...(csharp ? [{ skillId: csharp.id, name: csharp.name, level: "ADVANCED", yearsExperience: 3 }] : []),
      ...(dotnet ? [{ skillId: dotnet.id, name: dotnet.name, level: "INTERMEDIATE", yearsExperience: 3 }] : [])
    ];
    state.draftTargetSkillIds = [kotlin, pg].filter(Boolean).map(s => s.id);
    renderDraftChips();
    showToast("Sample Hero loaded");
  });

  document.getElementById("wizardConfirmBtn").addEventListener("click", async () => {
    const payload = {
      name: document.getElementById("learnerName").value || "Hero",
      experienceSummary: document.getElementById("experienceSummary").value,
      currentSkills: state.draftCurrentSkills,
      goal: {
        title: document.getElementById("goalTitle").value || "Target Stack",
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
    showToast("Learning Path built!");
    if (state.llmEnabled) {
      await runGapInsightsPopup();
    }
  });

  document.getElementById("openAddSkillBtn").addEventListener("click", () => {
    document.getElementById("toolsMenu").classList.add("hidden");
    document.getElementById("addSkillModal").classList.remove("hidden");
    document.getElementById("customQuestInput").focus();
  });
  document.getElementById("closeAddSkillBtn").addEventListener("click", () => {
    document.getElementById("addSkillModal").classList.add("hidden");
  });

  document.getElementById("addCustomQuestBtn").addEventListener("click", async () => {
    if (!state.activeProfileId) return showToast("Create a profile first");
    const input = document.getElementById("customQuestInput");
    const val = input.value.trim();
    if (!val) return;
    await api(`/api/profiles/${state.activeProfileId}/gaps/adjust`, {
      method: "POST",
      body: JSON.stringify({ addSkills: [val] })
    });
    input.value = "";
    document.getElementById("addSkillModal").classList.add("hidden");
    await refreshGapsAndPath(true);
    showToast(`Added: ${val}`);
  });

  document.getElementById("closeGapInsightsBtn").addEventListener("click", () => {
    document.getElementById("gapInsightsModal").classList.add("hidden");
  });
  document.getElementById("gapInsightsDoneBtn").addEventListener("click", () => {
    document.getElementById("gapInsightsModal").classList.add("hidden");
  });

  document.getElementById("toggleExcludedBtn").addEventListener("click", () => {
    state.showExcluded = !state.showExcluded;
    renderCurrentView();
  });

  document.getElementById("openReplanBtn").addEventListener("click", () => {
    document.getElementById("replanModal").classList.remove("hidden");
  });
  document.getElementById("closeReplanModalBtn").addEventListener("click", () => {
    document.getElementById("replanModal").classList.add("hidden");
  });
  document.getElementById("confirmReplanBtn").addEventListener("click", async () => {
    const newTitle = document.getElementById("replanGoalInput").value.trim();
    const profile = state.profiles.find(p => p.id === state.activeProfileId);
    await api(`/api/profiles/${state.activeProfileId}/path/replan`, {
      method: "POST",
      body: JSON.stringify({
        newGoal: newTitle ? {
          title: newTitle,
          type: profile.goal.type,
          targetSkillIds: profile.goal.targetSkillIds,
          customSkills: profile.goal.customSkills
        } : null
      })
    });
    document.getElementById("replanGoalInput").value = "";
    document.getElementById("replanModal").classList.add("hidden");
    await loadProfiles(state.activeProfileId);
    showToast("Learning Path replanned");
  });
  document.getElementById("rebuildPathBtn").addEventListener("click", async () => {
    document.getElementById("replanModal").classList.add("hidden");
    await refreshGapsAndPath(true);
    showToast("Path rebuilt");
  });

  document.getElementById("themeToggleBtn").addEventListener("click", () => {
    const html = document.documentElement;
    html.setAttribute("data-theme", html.getAttribute("data-theme") === "dark" ? "light" : "dark");
  });

  /* ---------- LLM Controls ---------- */
  document.getElementById("extractSkillsBtn").addEventListener("click", async () => {
    const fileInput = document.getElementById("cvFileInput");
    const cvText = document.getElementById("cvTextInput").value.trim();
    const websiteUrl = document.getElementById("websiteUrlInput").value.trim() || null;
    try {
      const draft = await withAiMachine("EXTRACTING SKILLS FROM CV / PORTFOLIO...", async () => {
        if (fileInput.files && fileInput.files.length > 0) {
          const formData = new FormData();
          formData.append("file", fileInput.files[0]);
          const res = await fetch("/api/agent/extract-cv", { method: "POST", body: formData });
          const data = await res.json();
          if (!res.ok) throw new Error(data.error || "CV upload failed");
          return data;
        }
        if (cvText || websiteUrl) {
          return api("/api/agent/extract-skills", {
            method: "POST",
            body: JSON.stringify({ cvText, websiteUrl })
          });
        }
        throw new Error("Upload a file, paste text, or enter a URL");
      });
      if (draft.experienceSummary) document.getElementById("experienceSummary").value = draft.experienceSummary;
      draft.skills.forEach(s => {
        if (!state.draftCurrentSkills.some(x => x.name.toLowerCase() === s.name.toLowerCase())) {
          state.draftCurrentSkills.push(s);
        }
      });
      renderDraftChips();
      showAiNotification(
        `✨ CV Extraction (${draft.source})`,
        `Detected ${draft.skills.length} skill(s): ${draft.skills.map(s => s.name).join(", ")}`,
        draft.fallbackUsed
      );
    } catch (err) {
      showAiNotification("AI Extraction Error", err.message, true);
    }
  });

  document.getElementById("aiGapInsightsBtn").addEventListener("click", async () => {
    document.getElementById("toolsMenu").classList.add("hidden");
    await runGapInsightsPopup();
  });

  document.getElementById("aiRefineRoadmapBtn").addEventListener("click", async () => {
    if (!state.activeProfileId) return;
    try {
      const resp = await withAiMachine("OPTIMIZING LEARNING PATH & MILESTONES...", () =>
        api(`/api/agent/roadmap/${state.activeProfileId}`, { method: "POST" })
      );
      state.currentPathResponse = resp.updatedPath;
      renderHud(resp.updatedPath);
      renderCurrentView();
      showAiNotification(`✨ AI Path Optimized (${resp.source})`, resp.summary, resp.fallbackUsed);
    } catch (err) {
      showAiNotification("AI Optimize Error", err.message, true);
    }
  });

  document.getElementById("openCoachBtn").addEventListener("click", () => {
    document.getElementById("coachModal").classList.remove("hidden");
  });
  document.getElementById("closeCoachModalBtn").addEventListener("click", () => {
    document.getElementById("coachModal").classList.add("hidden");
  });
  document.getElementById("askCoachBtn").addEventListener("click", async () => {
    if (!state.activeProfileId) return;
    const out = document.getElementById("coachOutput");
    out.innerHTML = `<p class="muted">Consulting AI Advisor...</p>`;
    try {
      const resp = await withAiMachine("AI ADVISOR · COMPUTING NEXT STEPS...", () =>
        api("/api/agent/recommend", {
          method: "POST",
          body: JSON.stringify({
            profileId: state.activeProfileId,
            focusQuestion: document.getElementById("coachQuestionInput").value.trim() || null
          })
        })
      );
      out.innerHTML = `
        <p><strong>${escapeHtml(resp.source)}:</strong> ${escapeHtml(resp.summary)}</p>
        ${resp.advice.map(a => `
          <div class="exercise-box" style="margin-top:0.5rem">
            <strong>${escapeHtml(a.skillName)}</strong>: ${escapeHtml(a.whyItMatters)}<br/>
            <em>Mini-project:</em> ${escapeHtml(a.miniProject)}
          </div>
        `).join("")}
      `;
    } catch (err) {
      out.innerHTML = `<p class="muted">Error: ${escapeHtml(err.message)}</p>`;
    }
  });
}

async function runTeachMe(question = null) {
  const ctx = state.activeModalContext;
  if (!ctx || !state.activeProfileId) return;
  const out = document.getElementById("teachOutput");
  out.classList.remove("hidden");
  out.innerHTML = `<p class="muted">AI Tutor preparing personalized lesson...</p>`;
  try {
    const resp = await withAiMachine(`AI TUTOR · TEACHING "${ctx.topic.title.toUpperCase()}"...`, () =>
      api(`/api/agent/teach/${state.activeProfileId}/${ctx.step.id}`, {
        method: "POST",
        body: JSON.stringify({ topicTitle: ctx.topic.title, question })
      })
    );
    out.innerHTML = `
      <div class="detail-top">
        <strong>✨ Personalized Lesson (${escapeHtml(resp.source)})</strong>
        <span class="pill-dark">${resp.fallbackUsed ? "Offline" : "Live AI"}</span>
      </div>
      <p><strong>Bridge from your stack:</strong> ${escapeHtml(resp.analogyFromKnown)}</p>
      <p>${escapeHtml(resp.explanation)}</p>
      ${resp.codeExample ? `<pre class="detail-code"><code>${escapeHtml(resp.codeExample)}</code></pre>` : ""}
      ${resp.commonPitfalls?.length ? `<div><strong>Watch out for:</strong><ul>${resp.commonPitfalls.map(p => `<li>${escapeHtml(p)}</li>`).join("")}</ul></div>` : ""}
      ${resp.answerToQuestion ? `<div class="exercise-box"><strong>Answer:</strong> ${escapeHtml(resp.answerToQuestion)}</div>` : ""}
    `;
  } catch (err) {
    out.innerHTML = `<p class="muted">Error: ${escapeHtml(err.message)}</p>`;
  }
}

async function runPlaygroundEvaluate() {
  const ctx = state.activeModalContext;
  if (!ctx || !state.activeProfileId) return;
  const code = document.getElementById("playgroundEditor").value;
  const consoleEl = document.getElementById("playgroundConsole");
  consoleEl.classList.remove("hidden", "passed", "failed");
  consoleEl.innerHTML = `<p class="muted">Evaluating your code...</p>`;
  try {
    const resp = await withAiMachine(`CODE PLAYGROUND · EVALUATING ${ctx.step.skillName.toUpperCase()}...`, () =>
      api(`/api/agent/playground/${state.activeProfileId}/${ctx.step.id}`, {
        method: "POST",
        body: JSON.stringify({
          topicTitle: ctx.topic.title,
          exercisePrompt: ctx.topic.practiceTask,
          userCode: code
        })
      })
    );
    consoleEl.classList.add(resp.passed ? "passed" : "failed");
    consoleEl.innerHTML = `
      <div class="detail-top">
        <strong>${resp.passed ? "✅ Challenge Passed!" : "🔧 Needs a Tweak"}</strong>
        <span class="pill-dark">${escapeHtml(resp.source)}</span>
      </div>
      <pre class="pg-output-pre">${escapeHtml(resp.simulatedOutput)}</pre>
      <p>${escapeHtml(resp.feedback)}</p>
      ${resp.hint ? `<p class="muted"><strong>Hint:</strong> ${escapeHtml(resp.hint)}</p>` : ""}
      ${resp.improvedSnippet ? `<pre class="detail-code"><code>${escapeHtml(resp.improvedSnippet)}</code></pre>` : ""}
    `;
    showAiNotification(
      resp.passed ? "✅ Playground Passed" : "🔧 Playground Feedback",
      resp.feedback,
      resp.fallbackUsed
    );
  } catch (err) {
    consoleEl.innerHTML = `<p class="muted">Error: ${escapeHtml(err.message)}</p>`;
  }
}

async function runGenerateQuiz() {
  const ctx = state.activeModalContext;
  if (!ctx || !state.activeProfileId) return;
  const box = document.getElementById("quizContainer");
  box.innerHTML = `<p class="muted">Generating 2-question quick check...</p>`;
  try {
    const resp = await withAiMachine(`QUICK CHECK · CREATING QUIZ FOR "${ctx.topic.title.toUpperCase()}"...`, () =>
      api(`/api/agent/quiz/${state.activeProfileId}/${ctx.step.id}`, {
        method: "POST",
        body: JSON.stringify({ focusTopic: ctx.topic.title })
      })
    );
    box.innerHTML = resp.questions.map((q, qIdx) => `
      <div class="quiz-card" id="quizCard${qIdx}">
        <strong>${qIdx + 1}. ${escapeHtml(q.question)}</strong>
        ${q.options.map((opt, oIdx) => `
          <button class="quiz-opt" type="button"
            onclick="answerQuiz(${qIdx}, ${oIdx}, ${q.correctIndex}, '${escapeHtml(q.explanation).replace(/'/g, "\\'")}')">
            ${escapeHtml(opt)}
          </button>
        `).join("")}
        <p class="muted hidden" id="quizExp${qIdx}"></p>
      </div>
    `).join("");
  } catch (err) {
    box.innerHTML = `<p class="muted">Error: ${escapeHtml(err.message)}</p>`;
  }
}

window.answerQuiz = (qIdx, selectedIdx, correctIdx, explanation) => {
  const card = document.getElementById(`quizCard${qIdx}`);
  const buttons = card.querySelectorAll(".quiz-opt");
  buttons.forEach((btn, i) => {
    btn.disabled = true;
    if (i === correctIdx) btn.classList.add("correct");
    else if (i === selectedIdx) btn.classList.add("wrong");
  });
  const exp = document.getElementById(`quizExp${qIdx}`);
  exp.textContent = (selectedIdx === correctIdx ? "✓ Correct! " : "✗ Not quite. ") + explanation;
  exp.classList.remove("hidden");
};

async function runGapInsightsPopup() {
  if (!state.activeProfileId) return;
  try {
    const resp = await withAiMachine("ANALYZING SKILL GAPS & ECOSYSTEM BRIDGES...", () =>
      api(`/api/agent/gap-insights/${state.activeProfileId}`, { method: "POST" })
    );
    document.getElementById("gapInsightsSummary").textContent = resp.summary;
    const suggestions = resp.suggestedSkills || [];
    const box = document.getElementById("gapInsightsSuggestions");
    box.innerHTML = suggestions.length > 0
      ? suggestions.map(name => `
          <div class="bridge-card">
            <strong>${escapeHtml(name)}</strong>
            <span>Recommended by ${escapeHtml(resp.source)}</span>
            <div><button class="btn btn-emerald btn-sm" onclick="addSuggestedGapSkill('${escapeHtml(name)}'); this.disabled=true; this.textContent='Added ✓'">+ Add to Path</button></div>
          </div>
        `).join("")
      : `<p class="muted">No additional bridge skills needed beyond your current roadmap.</p>`;
    document.getElementById("gapInsightsModal").classList.remove("hidden");
    showAiNotification(`✨ AI Gap Analysis (${resp.source})`, resp.summary, resp.fallbackUsed);
  } catch (err) {
    showAiNotification("AI Gap Analysis Error", err.message, true);
  }
}

async function init() {
  const [skills, agentStatus] = await Promise.all([
    api("/api/skills"),
    api("/api/agent/status").catch(() => ({ enabled: false }))
  ]);
  state.skills = skills;
  state.llmEnabled = Boolean(agentStatus?.enabled);
  state.llmProvider = agentStatus?.provider || "deepseek";
  state.llmModel = agentStatus?.model || "deepseek-chat";

  if (state.llmEnabled) {
    document.querySelectorAll(".llm-only").forEach(el => el.classList.remove("hidden"));
  }
  populateSkillPickers();
  renderDraftChips();
  bindEvents();
  await loadProfiles();
}

init().catch(err => showToast(err.message));
