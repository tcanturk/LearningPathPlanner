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
  selectedQuestKey: null,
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

/* ---------- Top Matrix AI Computation Bar ---------- */
let matrixTimer = null;
function randomMatrixStream() {
  const glyphs = "01アイウエオカキクケコ∆ΣΩλ";
  let out = "";
  for (let i = 0; i < 42; i++) {
    out += glyphs[Math.floor(Math.random() * glyphs.length)];
    if (i % 6 === 5) out += " · ";
  }
  return out;
}

async function withAiMachine(operationName, asyncFn) {
  const bar = document.getElementById("aiMatrixBar");
  const stream = document.getElementById("matrixStream");
  const op = document.getElementById("matrixOp");
  const badge = document.getElementById("matrixBadge");

  if (state.llmEnabled) {
    bar.classList.add("computing");
    op.textContent = operationName;
    badge.textContent = "COMPUTING";
    clearInterval(matrixTimer);
    matrixTimer = setInterval(() => {
      stream.textContent = randomMatrixStream();
    }, 90);
  }

  try {
    return await asyncFn();
  } finally {
    if (state.llmEnabled) {
      clearInterval(matrixTimer);
      bar.classList.remove("computing");
      stream.textContent = `01 · ${state.llmProvider.toUpperCase()} (${state.llmModel}) · STANDBY`;
      op.textContent = "Idle — AI Engine Ready";
      badge.textContent = "ONLINE";
    }
  }
}

/* ---------- Unified Skill Pickers (Step 1: Known, Step 2: Targets) ---------- */
function populateSkillPickers() {
  const categories = [...new Set(state.skills.map(s => s.category || "general"))].sort();
  const catOpts = `<option value="all">All Categories</option>` +
    categories.map(c => `<option value="${c}">${c}</option>`).join("");
  document.getElementById("skillCategoryFilter1").innerHTML = catOpts;
  document.getElementById("skillCategoryFilter2").innerHTML = catOpts;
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
  }).join("") || `<span class="muted">Pick target stacks to master</span>`;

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
    <strong>Ready to Forge Quest Map?</strong>
    <p class="muted"><strong>Known:</strong> ${escapeHtml(known)}</p>
    <p class="muted"><strong>Targets:</strong> ${escapeHtml(targets)}</p>
  `;
}

window.removeDraftCurrent = (idx) => { state.draftCurrentSkills.splice(idx, 1); renderDraftChips(); };
window.removeDraftTarget = (id) => { state.draftTargetSkillIds = state.draftTargetSkillIds.filter(x => x !== id); renderDraftChips(); };

/* ---------- 2-Step Wizard Control ---------- */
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
    document.getElementById("wizardSubtitle").textContent = "First, add what you already know (saved separately in your profile).";
    s1.classList.remove("hidden");
    s2.classList.add("hidden");
    backBtn.classList.add("hidden");
    nextBtn.classList.remove("hidden");
    confirmBtn.classList.add("hidden");
  } else {
    document.getElementById("wizardStepBadge").textContent = "STEP 2 OF 2";
    document.getElementById("wizardTitle").textContent = "Where Are You Going? — Target Stacks";
    document.getElementById("wizardSubtitle").textContent = "Pick your target stacks and confirm to forge your Quest Map.";
    s1.classList.add("hidden");
    s2.classList.remove("hidden");
    backBtn.classList.remove("hidden");
    nextBtn.classList.add("hidden");
    confirmBtn.classList.remove("hidden");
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

/* ---------- Profile & Quest Map Loading ---------- */
async function loadProfiles(selectId = null) {
  state.profiles = await api("/api/profiles");
  const select = document.getElementById("profileSelect");
  if (state.profiles.length === 0) {
    select.innerHTML = `<option value="">(No heroes yet)</option>`;
    state.activeProfileId = null;
    openWizardModal(true);
    return;
  }
  select.innerHTML = state.profiles.map(p =>
    `<option value="${p.id}">${escapeHtml(p.name)} — ${escapeHtml(p.goal.title)}</option>`
  ).join("");

  const targetId = selectId && state.profiles.some(p => p.id === selectId)
    ? selectId
    : state.profiles[0].id;
  select.value = targetId;
  await selectProfile(targetId);
}

async function selectProfile(profileId) {
  state.activeProfileId = profileId;
  state.selectedQuestKey = null;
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
  renderDuolingoQuestMap(pathResp, gaps);
}

/* ---------- Topic DAG & Quest Progress ---------- */
function getUnitTopics(step) {
  if (step.coreTopics && step.coreTopics.length > 0) {
    return step.coreTopics.map((t, idx) => ({
      ...t,
      id: t.id || `t${idx + 1}`,
      dependsOn: t.dependsOn || (idx === 0 ? [] : [`t${idx}`])
    }));
  }
  return [{
    id: "t1",
    title: `${step.skillName} Fundamentals`,
    explanation: step.milestoneNote || `Learn core concepts of ${step.skillName}.`,
    example: `// Hands-on ${step.skillName} starter`,
    practiceTask: `Build a small working example in ${step.skillName}.`,
    dependsOn: []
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

function computeTotalQuestProgress(steps) {
  let total = 0;
  let done = 0;
  let firstNextKey = null;
  const stepDoneMap = new Map(steps.map(s => [s.skillName, s.status === "DONE" || s.status === "SKIPPED"]));

  for (const step of steps) {
    const topics = getUnitTopics(step);
    const completedSet = new Set(step.completedSubTopics || []);
    const prereqUnitsMet = (step.prerequisiteNames || []).every(p => stepDoneMap.get(p) === true);

    for (const topic of topics) {
      total++;
      const isDone = step.status === "DONE" || completedSet.has(topic.title);
      if (isDone) {
        done++;
      } else if (!firstNextKey) {
        const depsDone = (topic.dependsOn || []).every(depId => {
          const depTopic = topics.find(x => x.id === depId);
          return depTopic && (step.status === "DONE" || completedSet.has(depTopic.title));
        });
        if (prereqUnitsMet && depsDone) {
          firstNextKey = `${step.id}::${topic.id}`;
        }
      }
    }
  }
  const percent = total === 0 ? 100 : Math.round((done * 100) / total);
  return { total, done, xp: done * 25, percent, firstNextKey };
}

/* ---------- HUD, Bridges & Map Rendering ---------- */
function renderHud(pathResp) {
  const { path, progress } = pathResp;
  const qProg = computeTotalQuestProgress(path.steps);

  document.getElementById("hudGoalTitle").textContent = `Quest: ${path.goalTitle}`;
  document.getElementById("hudXp").textContent = `${qProg.xp} XP · ${qProg.percent}%`;
  document.getElementById("hudCounts").textContent = `${qProg.done} / ${qProg.total} Quests`;
  document.getElementById("hudProgressFill").style.width = `${qProg.percent}%`;

  const nextBtn = document.getElementById("nextQuestBtn");
  if (qProg.firstNextKey) {
    const [sid, tid] = qProg.firstNextKey.split("::");
    nextBtn.disabled = false;
    nextBtn.onclick = () => openQuestMission(sid, tid);
  } else {
    nextBtn.disabled = true;
  }

  const banner = document.getElementById("impactBanner");
  if (progress.changeImpactNote) {
    banner.textContent = progress.changeImpactNote;
    banner.classList.remove("hidden");
  } else {
    banner.classList.add("hidden");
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
  strip.innerHTML = `
    <div class="section-head">
      <strong>🌉 Recommended Ecosystem Bridges (Missing from Current Map)</strong>
      <span class="muted">Based on your existing stack → target transition</span>
    </div>
    <div class="bridge-items">
      ${bridges.map(b => `
        <div class="bridge-pill" title="${escapeHtml(b.reason)}">
          <span><strong>${escapeHtml(b.skillName)}</strong> <span class="muted">(replaces ${escapeHtml(b.replacesOrFrom)})</span></span>
          <button class="btn btn-primary btn-sm" onclick="addSuggestedGapSkill('${escapeHtml(b.skillName)}')">+ Add Quest</button>
        </div>
      `).join("")}
    </div>
  `;
}

function renderDuolingoQuestMap(pathResp, gaps) {
  const container = document.getElementById("questTiers");
  const steps = pathResp.path.steps;

  if (steps.length === 0) {
    container.innerHTML = `<p class="muted">All target skills are already mastered! Edit your targets or add custom quests.</p>`;
    document.getElementById("questConnectors").innerHTML = "";
    return;
  }

  const qProg = computeTotalQuestProgress(steps);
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

    const removeKey = step.skillId ? `id:${step.skillId}` : `custom:${step.skillName.toLowerCase()}`;

    const rowsHtml = [...rowsMap.keys()].sort((a, b) => a - b).map(depth => {
      const rowNodes = rowsMap.get(depth).map(topic => {
        const key = `${step.id}::${topic.id}`;
        const isDone = step.status === "DONE" || completedSet.has(topic.title);
        const depsDone = (topic.dependsOn || []).every(depId => {
          const depTopic = topics.find(x => x.id === depId);
          return depTopic && (step.status === "DONE" || completedSet.has(depTopic.title));
        });
        const isUnlocked = prereqUnitsMet && depsDone;
        const isNext = key === qProg.firstNextKey;

        let orbStateCls = `sim-${band.cls}`;
        let icon = topic.id.replace("t", "");
        if (isDone) { orbStateCls = "is-done"; icon = "✓"; }
        else if (isNext) { orbStateCls += " is-next"; icon = "▶"; }
        else if (!isUnlocked) { orbStateCls = "is-locked"; icon = "🔒"; }

        const depIdsAttr = (topic.dependsOn || []).map(d => `${step.id}::${d}`).join(",");

        return `
          <div class="quest-orb-wrap"
               data-quest-key="${key}"
               data-deps="${depIdsAttr}"
               onclick="openQuestMission('${step.id}', '${topic.id}')">
            <div class="quest-orb ${orbStateCls}">${icon}</div>
            <div class="quest-orb-label">${escapeHtml(topic.title)}</div>
          </div>
        `;
      }).join("");
      return `<div class="dag-row">${rowNodes}</div>`;
    }).join("");

    return `
      <section class="unit-section" data-step-id="${step.id}">
        <div class="unit-banner sim-${band.cls} status-${step.status}">
          <div>
            <div class="unit-title-row">
              <span class="badge">CHAPTER ${unitIdx + 1} · ${escapeHtml(step.category)}</span>
              <h2>${escapeHtml(step.skillName)}</h2>
              <span class="sim-pill ${band.cls}">${Math.round(step.similarityScore * 100)}% match</span>
              <span class="muted">${unitDoneCount}/${topics.length} quests</span>
            </div>
            <p class="muted">${step.prerequisiteNames?.length ? `After: ${step.prerequisiteNames.join(" → ")} · ` : ""}${escapeHtml(step.milestoneNote)}</p>
          </div>
          <div class="unit-actions">
            <button class="btn btn-primary btn-sm" onclick="setStepStatus('${step.id}', 'DONE')">Complete Chapter</button>
            <button class="btn btn-ghost btn-sm" onclick="setStepStatus('${step.id}', 'SKIPPED')">Skip</button>
            <button class="btn btn-ghost btn-sm" onclick="excludeGap('${removeKey}')">Remove</button>
          </div>
        </div>
        <div class="unit-dag">${rowsHtml}</div>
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

  requestAnimationFrame(drawQuestConnectors);
}

function drawQuestConnectors() {
  const svg = document.getElementById("questConnectors");
  const canvas = document.getElementById("questCanvas");
  if (!svg || !canvas) return;
  const rect = canvas.getBoundingClientRect();
  svg.setAttribute("viewBox", `0 0 ${rect.width} ${rect.height}`);

  const orbsByKey = new Map();
  canvas.querySelectorAll(".quest-orb-wrap").forEach(wrap => {
    const key = wrap.getAttribute("data-quest-key");
    const orb = wrap.querySelector(".quest-orb");
    if (key && orb) orbsByKey.set(key, orb);
  });

  const paths = [];
  canvas.querySelectorAll(".quest-orb-wrap").forEach(wrap => {
    const childKey = wrap.getAttribute("data-quest-key");
    const depsAttr = wrap.getAttribute("data-deps") || "";
    const childOrb = orbsByKey.get(childKey);
    if (!childOrb || !depsAttr) return;

    depsAttr.split(",").filter(Boolean).forEach(parentKey => {
      const parentOrb = orbsByKey.get(parentKey);
      if (!parentOrb) return;
      const pRect = parentOrb.getBoundingClientRect();
      const cRect = childOrb.getBoundingClientRect();

      const x1 = pRect.left - rect.left + pRect.width / 2;
      const y1 = pRect.bottom - rect.top;
      const x2 = cRect.left - rect.left + cRect.width / 2;
      const y2 = cRect.top - rect.top;
      const midY = (y1 + y2) / 2;

      const isDone = parentOrb.classList.contains("is-done");
      const stroke = isDone ? "var(--status-done)" : "var(--border)";
      const dash = isDone ? "" : `stroke-dasharray="5 4"`;

      paths.push(`<path d="M ${x1} ${y1} C ${x1} ${midY}, ${x2} ${midY}, ${x2} ${y2}"
        fill="none" stroke="${stroke}" stroke-width="3" ${dash} />`);
    });
  });
  svg.innerHTML = paths.join("");
}

/* ---------- Centered Single-Quest Mission Modal (Zero Right Sidebar) ---------- */
window.openQuestMission = (stepId, topicId) => {
  state.selectedQuestKey = `${stepId}::${topicId}`;
  const step = state.currentPathResponse?.path?.steps?.find(s => s.id === stepId);
  if (!step) return;

  const topics = getUnitTopics(step);
  const topic = topics.find(t => t.id === topicId) || topics[0];
  const completedSet = new Set(step.completedSubTopics || []);
  const isDone = step.status === "DONE" || completedSet.has(topic.title);

  document.getElementById("missionBadge").textContent = `${step.skillName} · ${topic.id.toUpperCase()}`;
  document.getElementById("missionCategory").textContent = step.category;
  document.getElementById("missionTitle").textContent = topic.title;

  const band = similarityBand(step.similarityScore);
  document.getElementById("missionSimilarity").innerHTML = `
    <strong>Readiness: ${Math.round(step.similarityScore * 100)}% (${band.label})</strong>
    <span class="muted">${escapeHtml(step.similarityReason)}</span>
  `;

  const depTitles = (topic.dependsOn || [])
    .map(d => topics.find(x => x.id === d)?.title)
    .filter(Boolean);
  document.getElementById("missionPrereqs").innerHTML = depTitles.length
    ? `Unlocks after: ${depTitles.map(t => `<span class="badge badge-muted">${escapeHtml(t)}</span>`).join(" + ")}`
    : `Entry Quest for ${escapeHtml(step.skillName)}`;

  document.getElementById("missionLesson").innerHTML = `
    <p>${escapeHtml(topic.explanation)}</p>
    <pre><code>${escapeHtml(topic.example)}</code></pre>
    <p class="muted"><strong>Mission:</strong> ${escapeHtml(topic.practiceTask)}</p>
  `;

  const aiOut = document.getElementById("missionAiOutput");
  aiOut.classList.add("hidden");
  aiOut.innerHTML = "";
  document.getElementById("missionAiTutorBtn").onclick = () => runAiTutor(step.id, topic.title);

  document.getElementById("missionFooter").innerHTML = isDone
    ? `<button class="btn btn-ghost" onclick="toggleQuestDone('${step.id}', '${topic.id}', false)">Mark Incomplete</button>`
    : `<button class="btn btn-primary" onclick="toggleQuestDone('${step.id}', '${topic.id}', true)">Complete Quest (+25 XP) ✓</button>`;

  document.getElementById("questMissionModal").classList.remove("hidden");
};

window.toggleQuestDone = async (stepId, topicId, markDone) => {
  const step = state.currentPathResponse?.path?.steps?.find(s => s.id === stepId);
  if (!step) return;
  const topics = getUnitTopics(step);
  const topic = topics.find(t => t.id === topicId);
  if (!topic) return;

  const set = new Set(step.completedSubTopics || []);
  if (markDone) set.add(topic.title); else set.delete(topic.title);
  const allDone = topics.length > 0 && set.size === topics.length;
  const nextStatus = allDone ? "DONE" : (set.size > 0 ? "IN_PROGRESS" : "PENDING");
  await window.setStepStatus(stepId, nextStatus, Array.from(set));
  document.getElementById("questMissionModal").classList.add("hidden");
};

window.setStepStatus = async (stepId, status, completedSubTopics = null) => {
  if (!state.activeProfileId) return;
  const body = { status };
  if (completedSubTopics !== null) body.completedSubTopics = completedSubTopics;
  const updated = await api(`/api/profiles/${state.activeProfileId}/path/steps/${stepId}`, {
    method: "PATCH",
    body: JSON.stringify(body)
  });
  state.currentPathResponse = updated;
  renderHud(updated);
  renderDuolingoQuestMap(updated, state.currentGaps);
  showToast(`Progress saved (+XP)`);
};

window.excludeGap = async (key) => {
  if (!state.activeProfileId) return;
  await api(`/api/profiles/${state.activeProfileId}/gaps/adjust`, {
    method: "POST",
    body: JSON.stringify({ removeSkillKeys: [key] })
  });
  await refreshGapsAndPath(true);
  showToast("Chapter removed from Quest Map");
};

window.restoreGap = async (key) => {
  if (!state.activeProfileId) return;
  await api(`/api/profiles/${state.activeProfileId}/gaps/adjust`, {
    method: "POST",
    body: JSON.stringify({ restoreSkillKeys: [key] })
  });
  await refreshGapsAndPath(true);
  showToast("Chapter restored");
};

window.addSuggestedGapSkill = async (skillName) => {
  if (!state.activeProfileId) return;
  await api(`/api/profiles/${state.activeProfileId}/gaps/adjust`, {
    method: "POST",
    body: JSON.stringify({ addSkills: [skillName] })
  });
  await refreshGapsAndPath(true);
  showToast(`Added '${skillName}' to Quest Map`);
};

async function runAiTutor(stepId, focusTopic) {
  const out = document.getElementById("missionAiOutput");
  out.classList.remove("hidden");
  out.innerHTML = `<p class="muted">AI Tutor preparing deep-dive...</p>`;
  try {
    const resp = await withAiMachine(`AI TUTOR · GENERATING TRACKED SUB-TASKS FOR "${focusTopic.toUpperCase()}"`, () =>
      api(`/api/agent/tutor/${state.activeProfileId}/${stepId}`, {
        method: "POST",
        body: JSON.stringify({ focusTopic })
      })
    );
    if (resp.updatedPath) {
      state.currentPathResponse = resp.updatedPath;
      renderHud(resp.updatedPath);
      renderDuolingoQuestMap(resp.updatedPath, state.currentGaps);
      showToast(`Saved ${resp.subTopics.length} sub-tasks as Quest Nodes on the map!`);
    }
    out.innerHTML = `
      <div class="section-head" style="display:flex;justify-content:space-between;align-items:center">
        <strong>${escapeHtml(resp.source)} (${escapeHtml(resp.model)})</strong>
        <span class="badge">${resp.fallbackUsed ? "Fallback" : "Live AI"}</span>
      </div>
      <p>${escapeHtml(resp.summary)}</p>
      ${resp.subTopics.map(st => `
        <div class="lesson-box" style="margin-top:0.5rem">
          <strong>${escapeHtml(st.title)}</strong>
          <p>${escapeHtml(st.explanation)}</p>
          <pre><code>${escapeHtml(st.example)}</code></pre>
          <p class="muted"><strong>Practice:</strong> ${escapeHtml(st.practiceTask)}</p>
        </div>
      `).join("")}
    `;
  } catch (err) {
    out.innerHTML = `<p class="muted">Error: ${escapeHtml(err.message)}</p>`;
  }
}

/* ---------- Events ---------- */
function bindEvents() {
  window.addEventListener("resize", drawQuestConnectors);
  document.getElementById("skillSearchInput1").addEventListener("input", () => filterPicker(1));
  document.getElementById("skillCategoryFilter1").addEventListener("change", () => filterPicker(1));
  document.getElementById("skillSearchInput2").addEventListener("input", () => filterPicker(2));
  document.getElementById("skillCategoryFilter2").addEventListener("change", () => filterPicker(2));

  document.getElementById("profileSelect").addEventListener("change", (e) => {
    if (e.target.value) selectProfile(e.target.value);
  });

  document.getElementById("newProfileBtn").addEventListener("click", () => openWizardModal(true));
  document.getElementById("editProfileBtn").addEventListener("click", () => openWizardModal(false));
  document.getElementById("closeWizardBtn").addEventListener("click", () => {
    document.getElementById("wizardModal").classList.add("hidden");
  });
  document.getElementById("closeMissionBtn").addEventListener("click", () => {
    document.getElementById("questMissionModal").classList.add("hidden");
  });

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
    const docker = pick("Docker");

    document.getElementById("learnerName").value = "Deniz";
    document.getElementById("goalType").value = "STACK";
    document.getElementById("goalTitle").value = "C#/.NET Developer Moving to Kotlin & Cloud";
    document.getElementById("experienceSummary").value = "3 years building APIs in C# and .NET.";
    state.draftCurrentSkills = [
      ...(csharp ? [{ skillId: csharp.id, name: csharp.name, level: "ADVANCED", yearsExperience: 3 }] : []),
      ...(dotnet ? [{ skillId: dotnet.id, name: dotnet.name, level: "INTERMEDIATE", yearsExperience: 3 }] : [])
    ];
    state.draftTargetSkillIds = [kotlin, pg, docker].filter(Boolean).map(s => s.id);
    renderDraftChips();
    showToast("Sample Hero loaded — click Next to confirm targets");
  });

  document.getElementById("wizardConfirmBtn").addEventListener("click", async () => {
    const payload = {
      name: document.getElementById("learnerName").value || "Hero",
      experienceSummary: document.getElementById("experienceSummary").value,
      currentSkills: state.draftCurrentSkills,
      goal: {
        title: document.getElementById("goalTitle").value || "Target Quest",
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
    showToast("Quest Map forged! Saved to data/users/" + saved.id + ".json");
  });

  document.getElementById("addCustomQuestBtn").addEventListener("click", async () => {
    if (!state.activeProfileId) return showToast("Create a hero first");
    const input = document.getElementById("customQuestInput");
    const val = input.value.trim();
    if (!val) return;
    await api(`/api/profiles/${state.activeProfileId}/gaps/adjust`, {
      method: "POST",
      body: JSON.stringify({ addSkills: [val] })
    });
    input.value = "";
    await refreshGapsAndPath(true);
    showToast(`Added Quest: ${val}`);
  });

  document.getElementById("toggleExcludedBtn").addEventListener("click", () => {
    state.showExcluded = !state.showExcluded;
    renderDuolingoQuestMap(state.currentPathResponse, state.currentGaps);
  });

  document.getElementById("openReplanBtn").addEventListener("click", () => {
    document.getElementById("replanModal").classList.remove("hidden");
  });
  document.getElementById("closeReplanModalBtn").addEventListener("click", () => {
    document.getElementById("replanModal").classList.add("hidden");
  });
  document.getElementById("confirmReplanBtn").addEventListener("click", async () => {
    if (!state.activeProfileId) return;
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
    showToast("Quest Map replanned");
  });
  document.getElementById("rebuildPathBtn").addEventListener("click", async () => {
    if (!state.activeProfileId) return;
    document.getElementById("replanModal").classList.add("hidden");
    await refreshGapsAndPath(true);
    showToast("Quest Map rebuilt");
  });

  document.getElementById("themeToggleBtn").addEventListener("click", () => {
    const html = document.documentElement;
    html.setAttribute("data-theme", html.getAttribute("data-theme") === "dark" ? "light" : "dark");
  });

  /* ---------- LLM Actions with Top Matrix Bar ---------- */
  document.getElementById("extractSkillsBtn").addEventListener("click", async () => {
    const fileInput = document.getElementById("cvFileInput");
    const cvText = document.getElementById("cvTextInput").value.trim();
    const websiteUrl = document.getElementById("websiteUrlInput").value.trim() || null;

    try {
      const draft = await withAiMachine("SKILL DETECTION · EXTRACTING PROFILE FROM CV / URL", async () => {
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
        throw new Error("Upload a .pdf/.md/.txt file, paste text, or enter a URL");
      });

      if (draft.experienceSummary) {
        document.getElementById("experienceSummary").value = draft.experienceSummary;
      }
      draft.skills.forEach(s => {
        if (!state.draftCurrentSkills.some(x => x.name.toLowerCase() === s.name.toLowerCase())) {
          state.draftCurrentSkills.push(s);
        }
      });
      renderDraftChips();
      showToast(`Extracted ${draft.skills.length} skill(s) via ${draft.source}`);
    } catch (err) {
      showToast(err.message);
    }
  });

  document.getElementById("aiGapInsightsBtn").addEventListener("click", async () => {
    if (!state.activeProfileId) return showToast("Create a hero first");
    const banner = document.getElementById("aiInsightsBanner");
    banner.classList.remove("hidden");
    banner.innerHTML = `<span class="muted">Analyzing gaps & ecosystem bridges...</span>`;
    try {
      const resp = await withAiMachine("GAP ANALYSIS · COMPUTING ECOSYSTEM BRIDGES", () =>
        api(`/api/agent/gap-insights/${state.activeProfileId}`, { method: "POST" })
      );
      const chips = (resp.suggestedSkills || []).map(name =>
        `<button class="btn btn-primary btn-sm" onclick="addSuggestedGapSkill('${escapeHtml(name)}')">+ ${escapeHtml(name)}</button>`
      ).join("");
      banner.innerHTML = `
        <div><strong>AI Bridge Analysis (${escapeHtml(resp.source)}):</strong> ${escapeHtml(resp.summary)}</div>
        <div class="map-controls">${chips}<button class="btn btn-ghost btn-sm" onclick="document.getElementById('aiInsightsBanner').classList.add('hidden')">✕</button></div>
      `;
    } catch (err) {
      banner.innerHTML = `<span class="muted">Error: ${escapeHtml(err.message)}</span>`;
    }
  });

  document.getElementById("aiRefineRoadmapBtn").addEventListener("click", async () => {
    if (!state.activeProfileId) return showToast("Create a hero first");
    try {
      const resp = await withAiMachine("ROADMAP GENERATOR · TUNING HOURS & MILESTONES", () =>
        api(`/api/agent/roadmap/${state.activeProfileId}`, { method: "POST" })
      );
      state.currentPathResponse = resp.updatedPath;
      renderHud(resp.updatedPath);
      renderDuolingoQuestMap(resp.updatedPath, state.currentGaps);
      showToast(`Roadmap tuned (${resp.source})`);
    } catch (err) {
      showToast(err.message);
    }
  });

  document.getElementById("openCoachBtn").addEventListener("click", () => {
    document.getElementById("coachModal").classList.remove("hidden");
  });
  document.getElementById("closeCoachModalBtn").addEventListener("click", () => {
    document.getElementById("coachModal").classList.add("hidden");
  });
  document.getElementById("askCoachBtn").addEventListener("click", async () => {
    if (!state.activeProfileId) return showToast("Create a hero first");
    const out = document.getElementById("coachOutput");
    out.innerHTML = `<p class="muted">Consulting Quest Giver...</p>`;
    try {
      const resp = await withAiMachine("QUEST GIVER · COMPUTING NEXT STRATEGY", () =>
        api("/api/agent/recommend", {
          method: "POST",
          body: JSON.stringify({
            profileId: state.activeProfileId,
            focusQuestion: document.getElementById("coachQuestionInput").value.trim() || null
          })
        })
      );
      out.innerHTML = `
        <div style="display:flex;justify-content:space-between;align-items:center">
          <strong>${escapeHtml(resp.source)} (${escapeHtml(resp.model)})</strong>
          <span class="badge">${resp.fallbackUsed ? "Fallback" : "Live AI"}</span>
        </div>
        <p>${escapeHtml(resp.summary)}</p>
        ${resp.advice.map(a => `
          <div class="lesson-box" style="margin-top:0.5rem">
            <strong>${escapeHtml(a.skillName)}</strong>
            <p>${escapeHtml(a.whyItMatters)}</p>
            <p class="muted"><strong>Mini-project:</strong> ${escapeHtml(a.miniProject)}</p>
          </div>
        `).join("")}
      `;
    } catch (err) {
      out.innerHTML = `<p class="muted">Error: ${escapeHtml(err.message)}</p>`;
    }
  });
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
    document.getElementById("matrixStream").textContent =
      `01 · ${state.llmProvider.toUpperCase()} (${state.llmModel}) · STANDBY`;
  }
  populateSkillPickers();
  renderDraftChips();
  bindEvents();
  await loadProfiles();
}

init().catch(err => showToast(err.message));
