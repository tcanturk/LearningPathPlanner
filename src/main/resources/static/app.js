const state = {
  skills: [],
  profiles: [],
  activeProfileId: null,
  draftCurrentSkills: [],
  draftTargetSkillIds: [],
  currentGaps: null,
  currentPathResponse: null,
  selectedStepId: null,
  showExcluded: false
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
  if (score >= 0.65) return { cls: "high", label: "High Match" };
  if (score >= 0.35) return { cls: "med", label: "Related" };
  return { cls: "low", label: "New Territory" };
}

/* ---------- Unified Skill Picker ---------- */
function populateUnifiedPicker() {
  const categories = [...new Set(state.skills.map(s => s.category || "general"))].sort();
  const catFilter = document.getElementById("skillCategoryFilter");
  catFilter.innerHTML = `<option value="all">All Categories</option>` +
    categories.map(c => `<option value="${c}">${c}</option>`).join("");
  filterUnifiedPicker();
}

function filterUnifiedPicker() {
  const query = document.getElementById("skillSearchInput").value.trim().toLowerCase();
  const cat = document.getElementById("skillCategoryFilter").value;
  const select = document.getElementById("unifiedSkillSelect");
  const filtered = state.skills
    .filter(s => (cat === "all" || s.category === cat) && (!query || s.name.toLowerCase().includes(query)))
    .sort((a, b) => a.name.localeCompare(b.name));

  select.innerHTML = filtered.map(s => {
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
  `).join("") || `<span class="muted">None added yet</span>`;

  const tgt = document.getElementById("targetSkillsList");
  tgt.innerHTML = state.draftTargetSkillIds.map(id => {
    const skill = state.skills.find(s => s.id === id);
    return `
      <span class="chip">
        ${escapeHtml(skill ? skill.name : id)}
        <button type="button" onclick="removeDraftTarget(${id})">×</button>
      </span>
    `;
  }).join("") || `<span class="muted">Select target stacks</span>`;
}

window.removeDraftCurrent = (idx) => {
  state.draftCurrentSkills.splice(idx, 1);
  renderDraftChips();
};

window.removeDraftTarget = (id) => {
  state.draftTargetSkillIds = state.draftTargetSkillIds.filter(x => x !== id);
  renderDraftChips();
};

/* ---------- Profile & Quest Map Loading ---------- */
async function loadProfiles(selectId = null) {
  state.profiles = await api("/api/profiles");
  const select = document.getElementById("profileSelect");
  if (state.profiles.length === 0) {
    select.innerHTML = `<option value="">(No profiles)</option>`;
    state.activeProfileId = null;
    openProfileModal(true);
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
  state.selectedStepId = null;
  document.getElementById("detailDrawer").classList.add("hidden");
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
  renderQuestMap(pathResp, gaps);
  if (state.selectedStepId) {
    const stillExists = pathResp.path.steps.find(s => s.id === state.selectedStepId);
    if (stillExists) renderDetailDrawer(stillExists);
    else document.getElementById("detailDrawer").classList.add("hidden");
  }
}

/* ---------- HUD & Quest Map Rendering ---------- */
function renderHud(pathResp) {
  const { path, progress } = pathResp;
  document.getElementById("hudGoalTitle").textContent = `Goal: ${path.goalTitle}`;
  document.getElementById("hudPercent").textContent = `${progress.completionPercent}%`;
  document.getElementById("hudCounts").textContent =
    `${progress.completedSteps} / ${progress.totalSteps} Quests Done`;
  document.getElementById("hudProgressFill").style.width = `${progress.completionPercent}%`;

  const nextBtn = document.getElementById("nextQuestBtn");
  if (progress.nextStep) {
    nextBtn.disabled = false;
    nextBtn.textContent = `Next: Q${progress.nextStep.order} ${progress.nextStep.skillName} →`;
    nextBtn.onclick = () => selectQuestNode(progress.nextStep.id);
  } else {
    nextBtn.disabled = true;
    nextBtn.textContent = progress.isCompleted ? "All Quests Complete!" : "No Active Quests";
  }

  const banner = document.getElementById("impactBanner");
  if (progress.changeImpactNote) {
    banner.textContent = progress.changeImpactNote;
    banner.classList.remove("hidden");
  } else {
    banner.classList.add("hidden");
  }

  const logList = document.getElementById("changeLogList");
  logList.innerHTML = (path.changeLog || []).slice().reverse().map(e => `<li>${escapeHtml(e)}</li>`).join("");
}

function renderQuestMap(pathResp, gaps) {
  const tiersEl = document.getElementById("questTiers");
  const steps = pathResp.path.steps;

  if (steps.length === 0) {
    tiersEl.innerHTML = `<p class="muted">No missing skills found for this goal. Add a custom quest or edit your target stacks.</p>`;
    document.getElementById("questConnectors").innerHTML = "";
    return;
  }

  // Group into hierarchical tiers by prerequisite depth
  const tiers = new Map();
  steps.forEach(step => {
    const tierIdx = step.isCustom ? 99 : step.prerequisiteNames.length;
    if (!tiers.has(tierIdx)) tiers.set(tierIdx, []);
    tiers.get(tierIdx).push(step);
  });

  const sortedTierKeys = [...tiers.keys()].sort((a, b) => a - b);
  tiersEl.innerHTML = sortedTierKeys.map(tierKey => {
    const label = tierKey === 99
      ? "Custom Quests"
      : (tierKey === 0 ? "Tier 1 · Foundations" : `Tier ${tierKey + 1} · Specialized Quests`);
    const nodesHtml = tiers.get(tierKey).map(step => {
      const band = similarityBand(step.similarityScore);
      const totalTopics = step.coreTopics?.length || 0;
      const doneTopics = step.completedSubTopics?.length || 0;
      const selectedCls = step.id === state.selectedStepId ? "selected" : "";
      return `
        <div class="quest-node sim-${band.cls} status-${step.status} ${selectedCls}"
             data-step-id="${step.id}"
             data-skill-id="${step.skillId ?? ""}"
             data-parent-id="${step.parentId ?? ""}"
             onclick="selectQuestNode('${step.id}')">
          <div class="node-top">
            <span class="badge">Q${step.order} · ${escapeHtml(step.category)}</span>
            <span class="sim-pill ${band.cls}">${Math.round(step.similarityScore * 100)}%</span>
          </div>
          <div class="node-title">${escapeHtml(step.skillName)}</div>
          <div class="node-meta">
            <span>${step.status.replace("_", " ")}</span>
            <span>${totalTopics > 0 ? `${doneTopics}/${totalTopics} topics` : `~${step.estimatedHours}h`}</span>
          </div>
        </div>
      `;
    }).join("");
    return `
      <div class="tier-row">
        <div class="tier-label">${label}</div>
        <div class="tier-nodes">${nodesHtml}</div>
      </div>
    `;
  }).join("");

  // Excluded skills toggle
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

  requestAnimationFrame(drawConnectors);
}

function drawConnectors() {
  const svg = document.getElementById("questConnectors");
  const canvas = document.getElementById("questCanvas");
  if (!svg || !canvas) return;
  const rect = canvas.getBoundingClientRect();
  svg.setAttribute("viewBox", `0 0 ${rect.width} ${rect.height}`);

  const nodesBySkillId = new Map();
  canvas.querySelectorAll(".quest-node").forEach(el => {
    const sid = el.getAttribute("data-skill-id");
    if (sid) nodesBySkillId.set(sid, el);
  });

  const paths = [];
  canvas.querySelectorAll(".quest-node").forEach(childEl => {
    const pid = childEl.getAttribute("data-parent-id");
    if (!pid || !nodesBySkillId.has(pid)) return;
    const parentEl = nodesBySkillId.get(pid);
    const pRect = parentEl.getBoundingClientRect();
    const cRect = childEl.getBoundingClientRect();

    const x1 = pRect.left - rect.left + pRect.width / 2;
    const y1 = pRect.bottom - rect.top;
    const x2 = cRect.left - rect.left + cRect.width / 2;
    const y2 = cRect.top - rect.top;
    const midY = (y1 + y2) / 2;

    paths.push(`<path d="M ${x1} ${y1} C ${x1} ${midY}, ${x2} ${midY}, ${x2} ${y2}"
      fill="none" stroke="var(--border)" stroke-width="2" stroke-dasharray="4 3" />`);
  });
  svg.innerHTML = paths.join("");
}

/* ---------- Quest Detail Drawer ---------- */
window.selectQuestNode = (stepId) => {
  state.selectedStepId = stepId;
  const step = state.currentPathResponse?.path?.steps?.find(s => s.id === stepId);
  if (!step) return;
  renderQuestMap(state.currentPathResponse, state.currentGaps);
  renderDetailDrawer(step);
};

function renderDetailDrawer(step) {
  const drawer = document.getElementById("detailDrawer");
  drawer.classList.remove("hidden");

  document.getElementById("drawerOrderBadge").textContent = `Quest ${step.order}`;
  document.getElementById("drawerCategoryBadge").textContent = step.category;
  document.getElementById("drawerTitle").textContent = step.skillName;

  const band = similarityBand(step.similarityScore);
  document.getElementById("drawerSimilarityBox").innerHTML = `
    <div class="section-head">
      <strong>Similarity: ${step.similarityScore.toFixed(2)} (${band.label})</strong>
      <span class="muted">~${step.estimatedHours}h · ${step.targetLevel}</span>
    </div>
    <p class="muted">${escapeHtml(step.similarityReason || step.milestoneNote)}</p>
  `;

  const prereqsEl = document.getElementById("drawerPrereqs");
  prereqsEl.innerHTML = step.prerequisiteNames?.length
    ? `<span class="muted">Prerequisites: ${step.prerequisiteNames.map(p => `<span class="badge badge-muted">${escapeHtml(p)}</span>`).join(" → ")}</span>`
    : `<span class="muted">Foundation quest (no prerequisites)</span>`;

  const removeKey = step.skillId ? `id:${step.skillId}` : `custom:${step.skillName.toLowerCase()}`;
  document.getElementById("drawerActions").innerHTML = `
    <button class="btn btn-secondary btn-sm" onclick="setStepStatus('${step.id}', 'IN_PROGRESS')">Start Quest</button>
    <button class="btn btn-primary btn-sm" onclick="setStepStatus('${step.id}', 'DONE')">Complete</button>
    <button class="btn btn-ghost btn-sm" onclick="setStepStatus('${step.id}', 'SKIPPED')">Skip</button>
    <button class="btn btn-ghost btn-sm" onclick="setStepStatus('${step.id}', 'PENDING')">Reset</button>
    <button class="btn btn-ghost btn-sm" onclick="excludeGap('${removeKey}')">Remove</button>
  `;

  const topics = step.coreTopics || [];
  const doneSet = new Set(step.completedSubTopics || []);
  document.getElementById("drawerTopicCount").textContent = `${doneSet.size}/${topics.length} done`;

  const topicsEl = document.getElementById("drawerSubTopics");
  topicsEl.innerHTML = topics.length
    ? topics.map((t, idx) => `
      <div class="subtopic-card">
        <label>
          <input type="checkbox" ${doneSet.has(t.title) ? "checked" : ""}
            onchange="toggleSubTopic('${step.id}', ${idx}, this.checked)" />
          ${idx + 1}. ${escapeHtml(t.title)}
        </label>
        <p>${escapeHtml(t.explanation)}</p>
        <pre><code>${escapeHtml(t.example)}</code></pre>
        <p class="muted"><strong>Practice:</strong> ${escapeHtml(t.practiceTask)}</p>
      </div>
    `).join("")
    : `<p class="muted">No static sub-topics defined for this custom skill.</p>`;

  const aiOut = document.getElementById("drawerAiOutput");
  aiOut.classList.add("hidden");
  aiOut.innerHTML = "";
  document.getElementById("drawerAiTutorBtn").onclick = () => runAiTutor(step.id);
}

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
  renderQuestMap(updated, state.currentGaps);
  const step = updated.path.steps.find(s => s.id === stepId);
  if (step) renderDetailDrawer(step);
  showToast(`Quest updated: ${status}`);
};

window.toggleSubTopic = async (stepId, topicIdx, checked) => {
  const step = state.currentPathResponse?.path?.steps?.find(s => s.id === stepId);
  if (!step) return;
  const title = step.coreTopics[topicIdx]?.title;
  if (!title) return;
  const set = new Set(step.completedSubTopics || []);
  if (checked) set.add(title); else set.delete(title);
  const allDone = step.coreTopics.length > 0 && set.size === step.coreTopics.length;
  const nextStatus = allDone ? "DONE" : (set.size > 0 && step.status === "PENDING" ? "IN_PROGRESS" : step.status);
  await window.setStepStatus(stepId, nextStatus, Array.from(set));
};

window.excludeGap = async (key) => {
  if (!state.activeProfileId) return;
  await api(`/api/profiles/${state.activeProfileId}/gaps/adjust`, {
    method: "POST",
    body: JSON.stringify({ removeSkillKeys: [key] })
  });
  state.selectedStepId = null;
  document.getElementById("detailDrawer").classList.add("hidden");
  await refreshGapsAndPath(true);
  showToast("Quest removed from map");
};

window.restoreGap = async (key) => {
  if (!state.activeProfileId) return;
  await api(`/api/profiles/${state.activeProfileId}/gaps/adjust`, {
    method: "POST",
    body: JSON.stringify({ restoreSkillKeys: [key] })
  });
  await refreshGapsAndPath(true);
  showToast("Quest restored to map");
};

async function runAiTutor(stepId) {
  const out = document.getElementById("drawerAiOutput");
  out.classList.remove("hidden");
  out.innerHTML = `<p class="muted">Consulting AI Tutor...</p>`;
  try {
    const resp = await api(`/api/agent/tutor/${state.activeProfileId}/${stepId}`, {
      method: "POST",
      body: JSON.stringify({})
    });
    out.innerHTML = `
      <strong>${escapeHtml(resp.source)} (${escapeHtml(resp.model)})</strong>
      <p>${escapeHtml(resp.summary)}</p>
      ${resp.subTopics.map(st => `<p><strong>• ${escapeHtml(st.title)}:</strong> ${escapeHtml(st.practiceTask)}</p>`).join("")}
    `;
  } catch (err) {
    out.innerHTML = `<p class="muted">Error: ${escapeHtml(err.message)}</p>`;
  }
}

/* ---------- Modals ---------- */
function openProfileModal(isNew) {
  const modal = document.getElementById("profileModal");
  modal.classList.remove("hidden");
  if (isNew) {
    state.editingProfileId = null;
    document.getElementById("modalTitle").textContent = "Create Your Skill Profile";
    document.getElementById("learnerName").value = "";
    document.getElementById("goalTitle").value = "";
    document.getElementById("experienceSummary").value = "";
    state.draftCurrentSkills = [];
    state.draftTargetSkillIds = [];
  } else {
    const p = state.profiles.find(x => x.id === state.activeProfileId);
    if (!p) return openProfileModal(true);
    state.editingProfileId = p.id;
    document.getElementById("modalTitle").textContent = "Edit Skill Profile";
    document.getElementById("learnerName").value = p.name;
    document.getElementById("goalType").value = p.goal.type;
    document.getElementById("goalTitle").value = p.goal.title;
    document.getElementById("experienceSummary").value = p.experienceSummary || "";
    state.draftCurrentSkills = p.currentSkills.map(s => ({ ...s }));
    state.draftTargetSkillIds = [...p.goal.targetSkillIds];
  }
  renderDraftChips();
}

function bindEvents() {
  window.addEventListener("resize", drawConnectors);
  document.getElementById("skillSearchInput").addEventListener("input", filterUnifiedPicker);
  document.getElementById("skillCategoryFilter").addEventListener("change", filterUnifiedPicker);

  document.getElementById("profileSelect").addEventListener("change", (e) => {
    if (e.target.value) selectProfile(e.target.value);
  });

  document.getElementById("newProfileBtn").addEventListener("click", () => openProfileModal(true));
  document.getElementById("editProfileBtn").addEventListener("click", () => openProfileModal(false));
  document.getElementById("closeProfileModalBtn").addEventListener("click", () => {
    document.getElementById("profileModal").classList.add("hidden");
  });

  document.getElementById("closeDrawerBtn").addEventListener("click", () => {
    state.selectedStepId = null;
    document.getElementById("detailDrawer").classList.add("hidden");
    renderQuestMap(state.currentPathResponse, state.currentGaps);
  });

  document.getElementById("addAsCurrentBtn").addEventListener("click", () => {
    const id = Number(document.getElementById("unifiedSkillSelect").value);
    const skill = state.skills.find(s => s.id === id);
    if (!skill || state.draftCurrentSkills.some(s => s.skillId === id)) return;
    state.draftCurrentSkills.push({
      skillId: id,
      name: skill.name,
      level: document.getElementById("unifiedSkillLevel").value,
      yearsExperience: Number(document.getElementById("unifiedSkillYears").value) || 0
    });
    renderDraftChips();
  });

  document.getElementById("addAsTargetBtn").addEventListener("click", () => {
    const id = Number(document.getElementById("unifiedSkillSelect").value);
    if (!id || state.draftTargetSkillIds.includes(id)) return;
    state.draftTargetSkillIds.push(id);
    renderDraftChips();
  });

  document.getElementById("loadDemoBtn").addEventListener("click", () => {
    const pick = (n) => state.skills.find(s => s.name.toLowerCase() === n.toLowerCase());
    const java = pick("Java");
    const sql = pick("SQL");
    const csharp = pick("C#");
    const pg = pick("PostgreSQL");
    const next = pick("Next.js");
    const docker = pick("Docker");

    document.getElementById("learnerName").value = "Deniz";
    document.getElementById("goalType").value = "ROLE";
    document.getElementById("goalTitle").value = "Full-Stack Cloud & Multi-Stack Engineer";
    document.getElementById("experienceSummary").value = "3 years building backend services with Java and SQL.";
    state.draftCurrentSkills = [
      ...(java ? [{ skillId: java.id, name: java.name, level: "ADVANCED", yearsExperience: 3 }] : []),
      ...(sql ? [{ skillId: sql.id, name: sql.name, level: "INTERMEDIATE", yearsExperience: 2 }] : [])
    ];
    state.draftTargetSkillIds = [csharp, pg, next, docker].filter(Boolean).map(s => s.id);
    renderDraftChips();
    showToast("Sample profile loaded");
  });

  document.getElementById("saveProfileBtn").addEventListener("click", async () => {
    const payload = {
      name: document.getElementById("learnerName").value || "Learner",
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

    document.getElementById("profileModal").classList.add("hidden");
    await loadProfiles(saved.id);
    await refreshGapsAndPath(true);
    showToast("Quest Map generated!");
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
    await refreshGapsAndPath(true);
    showToast(`Added Quest: ${val}`);
  });

  document.getElementById("toggleExcludedBtn").addEventListener("click", () => {
    state.showExcluded = !state.showExcluded;
    renderQuestMap(state.currentPathResponse, state.currentGaps);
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
}

async function init() {
  state.skills = await api("/api/skills");
  populateUnifiedPicker();
  renderDraftChips();
  bindEvents();
  await loadProfiles();
}

init().catch(err => showToast(err.message));
