const state = {
  skills: [],
  profiles: [],
  activeProfileId: null,
  draftCurrentSkills: [],
  draftTargetSkillIds: [],
  currentGaps: null,
  currentPathResponse: null
};

async function api(url, options = {}) {
  const res = await fetch(url, {
    headers: { "Content-Type": "application/json", ...(options.headers || {}) },
    ...options
  });
  if (res.status === 204) return null;
  const data = await res.json().catch(() => ({}));
  if (!res.ok) {
    throw new Error(data.error || `Request failed (${res.status})`);
  }
  return data;
}

function showToast(msg) {
  const el = document.getElementById("toast");
  el.textContent = msg;
  el.classList.remove("hidden");
  clearTimeout(window.__toastTimer);
  window.__toastTimer = setTimeout(() => el.classList.add("hidden"), 3000);
}

function populateSkillSelects() {
  const currentSel = document.getElementById("currentSkillSelect");
  const targetSel = document.getElementById("targetSkillSelect");
  const sorted = [...state.skills].sort((a, b) => a.name.localeCompare(b.name));
  const optionsHtml = sorted.map(s => {
    const parent = s.parentName ? ` (${s.parentName})` : "";
    return `<option value="${s.id}">${s.name}${parent}</option>`;
  }).join("");
  currentSel.innerHTML = optionsHtml;
  targetSel.innerHTML = optionsHtml;
}

function renderDraftChips() {
  const currentList = document.getElementById("currentSkillsList");
  currentList.innerHTML = state.draftCurrentSkills.map((s, idx) => `
    <span class="chip">
      ${s.name} · ${s.level.toLowerCase()} (${s.yearsExperience}y)
      <button type="button" onclick="removeDraftCurrent(${idx})">×</button>
    </span>
  `).join("") || `<span class="muted">No current skills added yet.</span>`;

  const targetList = document.getElementById("targetSkillsList");
  targetList.innerHTML = state.draftTargetSkillIds.map(id => {
    const skill = state.skills.find(s => s.id === id);
    return `
      <span class="chip">
        ${skill ? skill.name : id}
        <button type="button" onclick="removeDraftTarget(${id})">×</button>
      </span>
    `;
  }).join("") || `<span class="muted">Select target skills from the graph.</span>`;
}

window.removeDraftCurrent = (idx) => {
  state.draftCurrentSkills.splice(idx, 1);
  renderDraftChips();
};

window.removeDraftTarget = (id) => {
  state.draftTargetSkillIds = state.draftTargetSkillIds.filter(x => x !== id);
  renderDraftChips();
};

async function loadProfiles(selectId = null) {
  state.profiles = await api("/api/profiles");
  const select = document.getElementById("profileSelect");
  if (state.profiles.length === 0) {
    select.innerHTML = `<option value="">(No saved profiles)</option>`;
    state.activeProfileId = null;
    return;
  }
  select.innerHTML = state.profiles.map(p =>
    `<option value="${p.id}">${p.name} — ${p.goal.title}</option>`
  ).join("");

  const targetId = selectId && state.profiles.some(p => p.id === selectId)
    ? selectId
    : state.profiles[0].id;
  select.value = targetId;
  await selectProfile(targetId);
}

async function selectProfile(profileId) {
  state.activeProfileId = profileId;
  const profile = state.profiles.find(p => p.id === profileId);
  if (!profile) return;

  document.getElementById("learnerName").value = profile.name;
  document.getElementById("goalType").value = profile.goal.type;
  document.getElementById("goalTitle").value = profile.goal.title;
  document.getElementById("experienceSummary").value = profile.experienceSummary || "";

  state.draftCurrentSkills = profile.currentSkills.map(s => ({ ...s }));
  state.draftTargetSkillIds = [...profile.goal.targetSkillIds];
  renderDraftChips();

  await refreshGapsAndPath();
}

async function refreshGapsAndPath(rebuildPath = false) {
  if (!state.activeProfileId) return;
  const [gaps, pathResp] = await Promise.all([
    api(`/api/profiles/${state.activeProfileId}/gaps`),
    api(`/api/profiles/${state.activeProfileId}/path${rebuildPath ? "?rebuild=true" : ""}`)
  ]);
  state.currentGaps = gaps;
  state.currentPathResponse = pathResp;
  renderGaps(gaps);
  renderPath(pathResp);
}

function renderGaps(gaps) {
  const meta = document.getElementById("gapMeta");
  const activeCount = gaps.missingSkills.filter(g => !g.excluded).length;
  meta.textContent = `Goal: ${gaps.goalTitle} | Known: ${gaps.knownSkills.length} | Active Missing Skills: ${activeCount}`;

  const list = document.getElementById("gapList");
  if (gaps.missingSkills.length === 0) {
    list.innerHTML = `<p class="muted">No missing skills detected! Add custom skills or update your goal.</p>`;
    return;
  }

  list.innerHTML = gaps.missingSkills.map(g => `
    <div class="gap-item ${g.excluded ? "excluded" : ""}">
      <div>
        <strong>${g.name}</strong>
        <span class="badge">Similarity: ${Number(g.similarityScore || 0).toFixed(2)}</span>
        ${g.parentName ? `<span class="badge">Parent: ${g.parentName}</span>` : ""}
        ${g.isCustom ? `<span class="badge badge-accent">Custom</span>` : ""}
        <div class="muted">${g.reason}${g.similarityReason ? ` · ${g.similarityReason}` : ""}</div>
      </div>
      <div>
        ${g.excluded
          ? `<button class="btn btn-secondary btn-sm" onclick="toggleGap('${g.key}', false)">Restore</button>`
          : `<button class="btn btn-ghost btn-sm" onclick="toggleGap('${g.key}', true)">Remove</button>`}
      </div>
    </div>
  `).join("");
}

window.toggleGap = async (key, remove) => {
  if (!state.activeProfileId) return;
  const payload = remove ? { removeSkillKeys: [key] } : { restoreSkillKeys: [key] };
  await api(`/api/profiles/${state.activeProfileId}/gaps/adjust`, {
    method: "POST",
    body: JSON.stringify(payload)
  });
  await refreshGapsAndPath(true);
  showToast(remove ? "Skill removed from gap analysis & path updated" : "Skill restored to path");
};

function renderPath(pathResp) {
  const { path, progress } = pathResp;
  document.getElementById("progressPercent").textContent = `${progress.completionPercent}%`;
  document.getElementById("progressCounts").textContent =
    `${progress.completedSteps} done · ${progress.skippedSteps} skipped · ${progress.remainingSteps} remaining`;
  document.getElementById("progressBarFill").style.width = `${progress.completionPercent}%`;
  document.getElementById("nextStepBox").textContent = progress.isCompleted
    ? "Goal Completed!"
    : (progress.nextStep ? `Next: Step ${progress.nextStep.order} — ${progress.nextStep.skillName}` : "No active steps");
  document.getElementById("changeImpactNote").textContent = progress.changeImpactNote;

  const stepsList = document.getElementById("stepsList");
  if (path.steps.length === 0) {
    stepsList.innerHTML = `<p class="muted">No steps in learning path yet.</p>`;
  } else {
    stepsList.innerHTML = path.steps.map(step => `
      <div class="step-card status-${step.status}">
        <div>
          <strong>Step ${step.order}: ${step.skillName}</strong>
          <span class="badge">${step.status}</span>
          <span class="badge">~${step.estimatedHours}h · ${step.targetLevel}</span>
          ${step.prerequisiteNames.length
            ? `<div class="muted">Prerequisites: ${step.prerequisiteNames.join(" → ")}</div>`
            : ""}
          <div class="muted">${step.milestoneNote}</div>
        </div>
        <div class="step-actions">
          <button class="btn btn-secondary btn-sm" onclick="openTutor('${step.id}')">Learn Sub-topics (AI Tutor)</button>
          <button class="btn btn-secondary btn-sm" onclick="setStepStatus('${step.id}', 'IN_PROGRESS')">In Progress</button>
          <button class="btn btn-primary btn-sm" onclick="setStepStatus('${step.id}', 'DONE')">Done</button>
          <button class="btn btn-ghost btn-sm" onclick="setStepStatus('${step.id}', 'SKIPPED')">Skip</button>
          <button class="btn btn-ghost btn-sm" onclick="setStepStatus('${step.id}', 'PENDING')">Reset</button>
        </div>
      </div>
    `).join("");
  }

  const logList = document.getElementById("changeLogList");
  logList.innerHTML = (path.changeLog || []).slice().reverse().map(entry => `<li>${entry}</li>`).join("");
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
  renderPath(updated);
  showToast(`Step updated to ${status}`);
};

window.openTutor = async (stepId) => {
  if (!state.activeProfileId) return;
  const panel = document.getElementById("tutorPanel");
  panel.classList.remove("hidden");
  panel.innerHTML = `<p class="muted">Generating AI Tutor sub-topic breakdown...</p>`;
  try {
    const resp = await api(`/api/agent/tutor/${state.activeProfileId}/${stepId}`, {
      method: "POST",
      body: JSON.stringify({})
    });
    const step = state.currentPathResponse.path.steps.find(s => s.id === stepId);
    const doneSet = new Set(step?.completedSubTopics || []);
    panel.innerHTML = `
      <div class="card-header">
        <h3>AI Tutor: ${resp.skillName} (${resp.source})</h3>
        <button class="btn btn-ghost btn-sm" onclick="document.getElementById('tutorPanel').classList.add('hidden')">Close</button>
      </div>
      <p>${resp.summary}</p>
      <div class="advice-grid">
        ${resp.subTopics.map((st, idx) => `
          <div class="subtopic-card">
            <label>
              <input type="checkbox" ${doneSet.has(st.title) ? "checked" : ""}
                onchange="toggleSubTopic('${stepId}', '${st.title.replace(/'/g, "\\'")}', this.checked)" />
              ${idx + 1}. ${st.title}
            </label>
            <p>${st.explanation}</p>
            <p class="muted"><strong>Example:</strong> ${st.example}</p>
            <p class="muted"><strong>Practice:</strong> ${st.practiceTask}</p>
          </div>
        `).join("")}
      </div>
    `;
  } catch (err) {
    panel.innerHTML = `<p class="muted">Tutor error: ${err.message}</p>`;
  }
};

window.toggleSubTopic = async (stepId, title, checked) => {
  const step = state.currentPathResponse?.path?.steps?.find(s => s.id === stepId);
  if (!step) return;
  const set = new Set(step.completedSubTopics || []);
  if (checked) set.add(title); else set.delete(title);
  const nextStatus = set.size > 0 && step.status === "PENDING" ? "IN_PROGRESS" : step.status;
  await window.setStepStatus(stepId, nextStatus, Array.from(set));
};

function bindEvents() {
  document.getElementById("profileSelect").addEventListener("change", (e) => {
    if (e.target.value) selectProfile(e.target.value);
  });

  document.getElementById("newProfileBtn").addEventListener("click", () => {
    state.activeProfileId = null;
    document.getElementById("learnerName").value = "";
    document.getElementById("goalTitle").value = "";
    document.getElementById("experienceSummary").value = "";
    state.draftCurrentSkills = [];
    state.draftTargetSkillIds = [];
    renderDraftChips();
    document.getElementById("gapList").innerHTML = "";
    document.getElementById("stepsList").innerHTML = "";
    showToast("Ready for a new profile");
  });

  document.getElementById("addCurrentSkillBtn").addEventListener("click", () => {
    const id = Number(document.getElementById("currentSkillSelect").value);
    const skill = state.skills.find(s => s.id === id);
    if (!skill) return;
    if (state.draftCurrentSkills.some(s => s.skillId === id)) return;
    state.draftCurrentSkills.push({
      skillId: id,
      name: skill.name,
      level: document.getElementById("currentSkillLevel").value,
      yearsExperience: Number(document.getElementById("currentSkillYears").value) || 0
    });
    renderDraftChips();
  });

  document.getElementById("addTargetSkillBtn").addEventListener("click", () => {
    const id = Number(document.getElementById("targetSkillSelect").value);
    if (!id || state.draftTargetSkillIds.includes(id)) return;
    state.draftTargetSkillIds.push(id);
    renderDraftChips();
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
    let saved;
    if (state.activeProfileId) {
      saved = await api(`/api/profiles/${state.activeProfileId}`, {
        method: "PUT",
        body: JSON.stringify(payload)
      });
    } else {
      saved = await api("/api/profiles", {
        method: "POST",
        body: JSON.stringify(payload)
      });
    }
    await loadProfiles(saved.id);
    await refreshGapsAndPath(true);
    showToast("Profile saved & learning path generated");
  });

  document.getElementById("loadDemoBtn").addEventListener("click", () => {
    const pick = (name) => state.skills.find(s => s.name.toLowerCase() === name.toLowerCase());
    const js = pick("JavaScript");
    const sql = pick("SQL");
    const next = pick("Next.js");
    const pg = pick("PostgreSQL");
    const docker = pick("Docker");

    document.getElementById("learnerName").value = "Deniz";
    document.getElementById("goalType").value = "ROLE";
    document.getElementById("goalTitle").value = "Full-Stack TypeScript & Cloud Engineer";
    document.getElementById("experienceSummary").value = "2 years building frontend features with JavaScript and basic SQL queries.";
    state.draftCurrentSkills = [
      ...(js ? [{ skillId: js.id, name: js.name, level: "INTERMEDIATE", yearsExperience: 2 }] : []),
      ...(sql ? [{ skillId: sql.id, name: sql.name, level: "BEGINNER", yearsExperience: 1 }] : [])
    ];
    state.draftTargetSkillIds = [next, pg, docker].filter(Boolean).map(s => s.id);
    renderDraftChips();
    showToast("Sample profile loaded — click 'Save Profile & Analyze'");
  });

  document.getElementById("extractSkillsBtn").addEventListener("click", async () => {
    const cvText = document.getElementById("cvTextInput").value.trim();
    const websiteUrl = document.getElementById("websiteUrlInput").value.trim() || null;
    if (!cvText && !websiteUrl) {
      return showToast("Paste CV text or enter a website URL first");
    }
    try {
      const draft = await api("/api/agent/extract-skills", {
        method: "POST",
        body: JSON.stringify({ cvText, websiteUrl })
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

  document.getElementById("addGapSkillBtn").addEventListener("click", async () => {
    if (!state.activeProfileId) return showToast("Save a profile first");
    const input = document.getElementById("customGapSkillInput");
    const val = input.value.trim();
    if (!val) return;
    await api(`/api/profiles/${state.activeProfileId}/gaps/adjust`, {
      method: "POST",
      body: JSON.stringify({ addSkills: [val] })
    });
    input.value = "";
    await refreshGapsAndPath(true);
    showToast(`Added '${val}' to gap analysis`);
  });

  document.getElementById("replanBtn").addEventListener("click", async () => {
    if (!state.activeProfileId) return showToast("Save a profile first");
    const newTitle = document.getElementById("replanGoalInput").value.trim();
    const profile = state.profiles.find(p => p.id === state.activeProfileId);
    const updated = await api(`/api/profiles/${state.activeProfileId}/path/replan`, {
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
    await loadProfiles(state.activeProfileId);
    renderPath(updated);
    showToast("Path replanned");
  });

  document.getElementById("rebuildPathBtn").addEventListener("click", async () => {
    if (!state.activeProfileId) return;
    await refreshGapsAndPath(true);
    showToast("Path rebuilt from current gaps");
  });

  document.getElementById("askAgentBtn").addEventListener("click", async () => {
    if (!state.activeProfileId) return showToast("Save a profile first");
    const out = document.getElementById("agentOutput");
    out.innerHTML = `<p class="muted">Consulting AI Learning Coach...</p>`;
    try {
      const resp = await api("/api/agent/recommend", {
        method: "POST",
        body: JSON.stringify({
          profileId: state.activeProfileId,
          focusQuestion: document.getElementById("agentQuestionInput").value.trim() || null
        })
      });
      out.innerHTML = `
        <div class="card-header">
          <strong>Source: ${resp.source} (${resp.model})</strong>
          <span class="badge ${resp.fallbackUsed ? "" : "badge-accent"}">
            ${resp.fallbackUsed ? "Fallback Mode" : "Live DeepSeek"}
          </span>
        </div>
        ${resp.fallbackReason ? `<p class="muted">Note: ${resp.fallbackReason}</p>` : ""}
        <p>${resp.summary}</p>
        <div class="advice-grid">
          ${resp.advice.map(a => `
            <div class="advice-card">
              <h4>${a.skillName}</h4>
              <p><strong>Why:</strong> ${a.whyItMatters}</p>
              <p><strong>Mini-project:</strong> ${a.miniProject}</p>
              <p class="muted"><strong>Resources:</strong> ${(a.resources || []).join(" · ")}</p>
            </div>
          `).join("")}
        </div>
      `;
    } catch (err) {
      out.innerHTML = `<p class="muted">Error: ${err.message}</p>`;
    }
  });
}

async function init() {
  state.skills = await api("/api/skills");
  populateSkillSelects();
  renderDraftChips();
  bindEvents();
  await loadProfiles();
}

init().catch(err => showToast(err.message));
