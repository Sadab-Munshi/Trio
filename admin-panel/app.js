const $ = (selector, root = document) => root.querySelector(selector);

const STORAGE = Object.freeze({
  config: "trio-admin-config-v1",
  session: "trio-admin-session-v1",
});

const state = {
  config: loadConfig(),
  session: loadStored(STORAGE.session),
  user: null,
  view: "overview",
  users: [],
  userPagination: { page: 1, per_page: 50, total: null, has_more: false, next_page: null, last_page: null },
  userSearch: "",
  models: [],
  connectors: [],
  loaded: { users: false, models: false, connectors: false },
  toastTimer: null,
};

const PAGE_TITLES = Object.freeze({
  overview: "Overview",
  users: "Users",
  models: "Models",
  connectors: "Connector marketplace",
});

function loadStored(key) {
  try {
    const value = sessionStorage.getItem(key);
    return value ? JSON.parse(value) : null;
  } catch {
    return null;
  }
}

function loadConfig() {
  const stored = loadStored(STORAGE.config);
  if (!stored) return null;
  try {
    return {
      projectUrl: normalizeProjectUrl(stored.projectUrl),
      publishableKey: validatePublishableKey(stored.publishableKey),
    };
  } catch {
    clearStored(STORAGE.config);
    clearStored(STORAGE.session);
    return null;
  }
}

function storeSessionValue(key, value) {
  try {
    sessionStorage.setItem(key, JSON.stringify(value));
    return true;
  } catch {
    return false;
  }
}

function clearStored(key) {
  try { sessionStorage.removeItem(key); } catch { /* Storage may be unavailable. */ }
}

function make(tag, className = "", text = null) {
  const element = document.createElement(tag);
  if (className) element.className = className;
  if (text !== null && text !== undefined) element.textContent = String(text);
  return element;
}

function append(parent, ...children) {
  for (const child of children.flat()) {
    if (child === null || child === undefined || child === false) continue;
    parent.append(child instanceof Node ? child : document.createTextNode(String(child)));
  }
  return parent;
}

function makeButton(label, className, onClick, { type = "button", disabled = false, title = "" } = {}) {
  const button = make("button", `button ${className}`.trim(), label);
  button.type = type;
  button.disabled = disabled;
  if (title) button.title = title;
  if (onClick) button.addEventListener("click", onClick);
  return button;
}

function inputControl(type, value = "", placeholder = "") {
  const input = document.createElement("input");
  input.type = type;
  input.value = value ?? "";
  input.placeholder = placeholder;
  if (type === "number") {
    input.inputMode = "numeric";
    input.step = "1";
  }
  return input;
}

function field(labelText, control, hint = "", className = "") {
  const label = make("label", `field ${className}`.trim());
  append(label, make("span", "", labelText), control);
  if (hint) append(label, make("small", "", hint));
  return label;
}

function textArea(value = "", placeholder = "", rows = 4) {
  const area = document.createElement("textarea");
  area.value = value ?? "";
  area.placeholder = placeholder;
  area.rows = rows;
  return area;
}

function selectControl(options, value) {
  const select = document.createElement("select");
  for (const optionValue of options) {
    const option = document.createElement("option");
    option.value = optionValue.value;
    option.textContent = option.label;
    select.append(option);
  }
  if (value !== undefined && value !== null) select.value = value;
  return select;
}

function checkboxField(labelText, checked) {
  const label = make("label", "checkbox-field");
  const input = document.createElement("input");
  input.type = "checkbox";
  input.checked = Boolean(checked);
  append(label, input, make("span", "", labelText));
  return { wrapper: label, input };
}

function safeText(value, fallback = "—") {
  if (typeof value === "string" && value.trim()) return value.trim();
  if (typeof value === "number" && Number.isFinite(value)) return String(value);
  return fallback;
}

function dateLabel(value) {
  if (!value) return "—";
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? "—" : new Intl.DateTimeFormat(undefined, {
    year: "numeric", month: "short", day: "numeric",
  }).format(date);
}

function compactNumber(value) {
  const numeric = Number(value ?? 0);
  return Number.isFinite(numeric) ? new Intl.NumberFormat().format(numeric) : "0";
}

function notify(message, kind = "success") {
  const toast = $("#toast");
  if (!toast) return;
  toast.textContent = message;
  toast.className = `toast${kind === "error" ? " is-error" : kind === "warn" ? " is-warn" : ""}`;
  toast.hidden = false;
  clearTimeout(state.toastTimer);
  state.toastTimer = setTimeout(() => { toast.hidden = true; }, 4800);
}

function setLoginError(message = "") {
  const error = $("#loginError");
  error.textContent = message;
  error.hidden = !message;
}

function normalizeProjectUrl(value) {
  const input = String(value ?? "").trim();
  let url;
  try { url = new URL(input); } catch { throw new Error("Enter a valid Supabase project URL."); }
  if (url.protocol !== "https:" || !url.hostname || url.username || url.password ||
      url.search || url.hash || (url.pathname !== "/" && url.pathname !== "")) {
    throw new Error("Use the HTTPS Supabase project origin without a path, query, or credentials.");
  }
  return url.origin;
}

function validatePublishableKey(value) {
  const key = String(value ?? "").trim();
  if (/^sb_publishable_[A-Za-z0-9_-]+$/.test(key)) return key;
  const jwt = key.split(".");
  if (jwt.length === 3 && /^[A-Za-z0-9_-]+$/.test(jwt[1])) {
    try {
      const base64 = jwt[1].replace(/-/g, "+").replace(/_/g, "/");
      const payload = JSON.parse(atob(base64 + "=".repeat((4 - base64.length % 4) % 4)));
      if (payload?.role === "anon") return key;
    } catch { /* Not a valid anon-key payload. */ }
  }
  throw new Error("Enter a Supabase publishable key or legacy anon key. Provider and service-role keys are not accepted.");
}

function currentConfig() {
  const projectUrl = normalizeProjectUrl($("#projectUrl").value);
  const publishableKey = validatePublishableKey($("#publishableKey").value);
  return { projectUrl, publishableKey };
}

function persistConfig(config) {
  state.config = config;
  if (!storeSessionValue(STORAGE.config, config)) {
    throw new Error("This browser could not save the temporary project connection. Enable session storage and try again.");
  }
}

function persistSession(session) {
  state.session = session;
  if (!storeSessionValue(STORAGE.session, session)) {
    throw new Error("This browser could not save the temporary sign-in session. Enable session storage and try again.");
  }
}

function localSignOut() {
  state.session = null;
  state.user = null;
  clearStored(STORAGE.session);
  showLogin();
}

function authEndpoint(path) {
  if (!state.config?.projectUrl) throw new Error("Set a Supabase project URL before signing in.");
  return `${state.config.projectUrl}${path}`;
}

async function parseResponse(response) {
  const raw = await response.text();
  if (!raw) return null;
  try { return JSON.parse(raw); } catch { return { message: "The server returned an unreadable response." }; }
}

function errorMessage(payload, status) {
  const candidate = payload?.error?.message ?? payload?.message ?? payload?.msg;
  if (typeof candidate === "string" && candidate.trim()) return candidate.trim().slice(0, 260);
  return `The request could not be completed (HTTP ${status}).`;
}

async function postAuth(path, body) {
  const response = await fetch(authEndpoint(path), {
    method: "POST",
    headers: {
      apikey: state.config.publishableKey,
      "Content-Type": "application/json",
      Accept: "application/json",
    },
    body: JSON.stringify(body),
    credentials: "omit",
    redirect: "error",
  });
  const payload = await parseResponse(response);
  if (!response.ok) throw new Error(errorMessage(payload, response.status));
  return payload;
}

async function refreshSession() {
  const refreshToken = state.session?.refresh_token;
  if (!refreshToken) throw new Error("Your admin session expired. Sign in again.");
  let next;
  try {
    next = await postAuth("/auth/v1/token?grant_type=refresh_token", { refresh_token: refreshToken });
  } catch {
    localSignOut();
    throw new Error("Your admin session expired. Sign in again.");
  }
  persistSession({
    ...next,
    expires_at: next.expires_at ?? Math.floor(Date.now() / 1000) + Number(next.expires_in ?? 3600),
  });
  return state.session.access_token;
}

async function accessToken() {
  if (!state.session?.access_token) throw new Error("Sign in to continue.");
  const expiresAt = Number(state.session.expires_at ?? 0);
  if (expiresAt && expiresAt * 1000 - Date.now() < 60_000) return refreshSession();
  return state.session.access_token;
}

async function api(path, { method = "GET", body, headers = {}, retryAuth = true } = {}) {
  const token = await accessToken();
  const requestHeaders = {
    apikey: state.config.publishableKey,
    Authorization: `Bearer ${token}`,
    Accept: "application/json",
    ...headers,
  };
  if (body !== undefined && !Object.keys(requestHeaders).some((key) => key.toLowerCase() === "content-type")) {
    requestHeaders["Content-Type"] = "application/json";
  }
  let response;
  try {
    response = await fetch(authEndpoint(path), {
      method,
      headers: requestHeaders,
      body: body === undefined ? undefined : JSON.stringify(body),
      credentials: "omit",
      redirect: "error",
    });
  } catch {
    throw new Error("Could not reach Supabase. Check the project URL, connection, and browser network settings.");
  }
  if (response.status === 401 && retryAuth && state.session?.refresh_token) {
    await refreshSession();
    return api(path, { method, body, headers, retryAuth: false });
  }
  const payload = await parseResponse(response);
  if (response.status === 401) {
    localSignOut();
    throw new Error("Your admin session expired. Sign in again.");
  }
  if (!response.ok) throw new Error(errorMessage(payload, response.status));
  return payload;
}

function functionCall(name, body) {
  return api(`/functions/v1/${encodeURIComponent(name)}`, {
    method: "POST",
    body,
  });
}

function restCall(table, { method = "GET", query = {}, body, prefer = "return=representation" } = {}) {
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(query)) {
    if (value !== undefined && value !== null) params.set(key, String(value));
  }
  const queryText = params.toString();
  const path = `/rest/v1/${encodeURIComponent(table)}${queryText ? `?${queryText}` : ""}`;
  const headers = {};
  if (prefer) headers.Prefer = prefer;
  return api(path, { method, body, headers });
}

async function recordAudit(action, targetType, targetId, changedFields) {
  try {
    await restCall("admin_audit_log", {
      method: "POST",
      prefer: "return=minimal",
      body: {
        admin_id: state.session?.user?.id,
        action,
        target_type: targetType,
        target_id: String(targetId).slice(0, 256),
        details: { changed_fields: changedFields },
      },
    });
    return true;
  } catch {
    return false;
  }
}

async function checkAdmin() {
  const result = await api("/rest/v1/rpc/is_admin", { method: "POST", body: {} });
  if (result !== true) throw new Error("This Supabase account does not have administrator access.");
  state.user = state.session?.user ?? null;
}

function showLogin() {
  $("#loginView").hidden = false;
  $("#appView").hidden = true;
  $("#password").value = "";
  if (state.config) {
    $("#projectUrl").value = state.config.projectUrl ?? "";
    $("#publishableKey").value = state.config.publishableKey ?? "";
  }
}

function showApp() {
  $("#loginView").hidden = true;
  $("#appView").hidden = false;
  $("#adminEmail").textContent = state.user?.email ?? "Administrator";
  try { $("#projectHost").textContent = new URL(state.config.projectUrl).hostname; }
  catch { $("#projectHost").textContent = "Connected"; }
  navigate(state.view || "overview");
}

function openDialog(title, description, content) {
  const dialog = $("#editorDialog");
  const root = $("#dialogContent");
  root.replaceChildren();
  const head = make("header", "dialog-head");
  const titleGroup = make("div");
  const heading = make("h2", "", title);
  heading.id = "dialogTitle";
  append(titleGroup, heading, make("p", "", description));
  const close = makeButton("×", "button-quiet button-small", () => dialog.close(), { title: "Close dialog" });
  close.setAttribute("aria-label", "Close dialog");
  append(head, titleGroup, close);
  append(root, head, content);
  dialog.showModal();
}

function showDialogError(form, message) {
  let error = $(".dialog-error", form);
  if (!error) {
    error = make("p", "dialog-error");
    error.setAttribute("role", "alert");
    const actions = $(".dialog-actions", form);
    form.insertBefore(error, actions ?? null);
  }
  error.textContent = message;
}

function removeDialogError(form) {
  $(".dialog-error", form)?.remove();
}

function statCard(label, value, foot) {
  const card = make("article", "stat-card");
  append(card,
    make("div", "stat-label", label),
    make("div", "stat-value", value),
    make("div", "stat-foot", foot),
  );
  return card;
}

function panel(title, subtitle, content) {
  const card = make("section", "panel");
  const head = make("header", "panel-head");
  append(head, make("div", "", null));
  const titleBox = head.firstElementChild;
  append(titleBox, make("h3", "", title), make("p", "", subtitle));
  append(card, head, content);
  return card;
}

function navigate(view) {
  if (!PAGE_TITLES[view]) return;
  state.view = view;
  $("#pageTitle").textContent = PAGE_TITLES[view];
  for (const button of document.querySelectorAll("[data-view]")) {
    button.classList.toggle("is-active", button.dataset.view === view);
  }
  $("#sidebar").classList.remove("is-open");
  renderCurrentView();
}

async function renderCurrentView() {
  const root = $("#pageContent");
  root.replaceChildren(make("div", "loading-state", "Loading workspace data…"));
  try {
    if (state.view === "overview") {
      await Promise.all([loadUsers(1, false), loadModels(false), loadConnectors(false)]);
      renderOverview();
    } else if (state.view === "users") {
      await loadUsers(state.userPagination.page || 1, false);
      renderUsers();
    } else if (state.view === "models") {
      await loadModels(false);
      renderModels();
    } else if (state.view === "connectors") {
      await loadConnectors(false);
      renderConnectors();
    }
  } catch (error) {
    root.replaceChildren();
    const message = make("div", "empty-state");
    append(message, make("div", "", null));
    append(message.firstElementChild, make("strong", "", "Workspace data could not be loaded"), make("p", "", error.message));
    root.append(message);
  }
}

async function loadUsers(page = 1, force = false) {
  if (state.loaded.users && !force && page === state.userPagination.page) return;
  const data = await functionCall("admin-list-users", { page, per_page: state.userPagination.per_page || 50 });
  state.users = Array.isArray(data?.users) ? data.users
    .filter((user) => user && typeof user === "object" && !Array.isArray(user))
    .map((user) => {
      const adminState = user.admin_state && typeof user.admin_state === "object" ? user.admin_state : null;
      return {
        ...user,
        admin_state: adminState ? {
          ...adminState,
          override_chat_base_url: storedHttpsUrl(adminState.override_chat_base_url, "Chat base URL"),
          override_chat_api_key_secret: storedSecretName(adminState.override_chat_api_key_secret),
          override_agent_base_url: storedHttpsUrl(adminState.override_agent_base_url, "Agent base URL"),
          override_agent_api_key_secret: storedSecretName(adminState.override_agent_api_key_secret),
        } : adminState,
      };
    }) : [];
  state.userPagination = data?.pagination ?? { page, per_page: 50, total: null, has_more: false, next_page: null, last_page: null };
  state.usageDay = data?.usage_day_utc ?? null;
  state.loaded.users = true;
}

async function loadModels(force = false) {
  if (state.loaded.models && !force) return;
  const rows = await restCall("model_catalog", {
    query: {
      select: "id,provider,model_id,display_name,role,enabled,sort_order,notes,base_url,api_key_secret,updated_at",
      order: "sort_order.asc,provider.asc,model_id.asc",
    },
  });
  state.models = Array.isArray(rows) ? rows
    .filter((model) => model && typeof model === "object" && !Array.isArray(model))
    .map((model) => ({
      ...model,
      base_url: storedHttpsUrl(model.base_url, "Model base URL"),
      api_key_secret: storedSecretName(model.api_key_secret),
    })) : [];
  state.loaded.models = true;
}

async function loadConnectors(force = false) {
  if (state.loaded.connectors && !force) return;
  const rows = await restCall("connector_catalog", {
    query: {
      select: "id,slug,name,description,category,icon_url,kind,mcp_url,auth_type,header_schema,enabled,featured,sort_order,min_app_version,updated_at",
      order: "sort_order.asc,name.asc",
    },
  });
  state.connectors = Array.isArray(rows) ? rows
    .filter((connector) => connector && typeof connector === "object" && !Array.isArray(connector))
    .map((connector) => ({
      ...connector,
      icon_url: storedHttpsUrl(connector.icon_url, "Icon URL"),
      mcp_url: connector.kind === "mcp_remote" ? storedMcpEndpoint(connector.mcp_url) : "",
      header_schema: visibleHeaderSchema(connector.header_schema),
    })) : [];
  state.loaded.connectors = true;
}

function renderOverview() {
  const root = $("#pageContent");
  root.replaceChildren();
  const heading = make("div", "page-heading");
  const copy = make("div");
  append(copy, make("h2", "", "Workspace health"), make("p", "", "A current snapshot of accounts and the configuration available to Trio clients."));
  append(heading, copy, makeButton("Refresh data", "button-quiet", () => refreshView()));
  const enabledModels = state.models.filter((model) => model.enabled === true).length;
  const enabledConnectors = state.connectors.filter((connector) => connector.enabled === true).length;
  const stats = make("div", "stat-grid");
  append(stats,
    statCard("Registered users", compactNumber(state.userPagination.total ?? state.users.length), state.userPagination.total === null ? "Total count not reported" : "Accounts in this project"),
    statCard("Enabled models", compactNumber(enabledModels), `${state.models.length} catalog entries`),
    statCard("Marketplace connectors", compactNumber(enabledConnectors), `${state.connectors.length} connector entries`),
    statCard("Suspended on this page", compactNumber(state.users.filter((user) => user.admin_state?.status === "suspended").length), "Use the Users page to manage access"),
  );
  const grid = make("div", "dashboard-grid");
  const quickBody = make("div", "panel-body quick-links");
  for (const [title, description, view] of [
    ["Review user accounts", "Inspect status, quota overrides, and chat-sync consent.", "users"],
    ["Configure models", "Manage model IDs and server-side secret names.", "models"],
    ["Curate connectors", "Publish or update the connector marketplace.", "connectors"],
  ]) {
    const link = make("button", "quick-link");
    link.type = "button";
    const label = make("div");
    append(label, make("strong", "", title), make("span", "", description));
    append(link, label, make("span", "arrow", "→"));
    link.addEventListener("click", () => navigate(view));
    quickBody.append(link);
  }
  const securityBody = make("div", "panel-body");
  const security = make("div", "notice-card");
  append(security,
    make("strong", "", "Credential boundary"),
    document.createTextNode(" — Provider API key values stay in Supabase Edge Function secrets. This panel only accepts a secret variable name, such as "),
    make("span", "mono", "OPENAI_API_KEY"),
    document.createTextNode("; it never fetches, stores, or displays the value."),
  );
  append(securityBody, security);
  append(grid,
    panel("Quick actions", "Choose an area to manage.", quickBody),
    panel("Security model", "The site is public; authorization lives in Supabase.", securityBody),
  );
  append(root, heading, stats, grid);
}

function badge(label, kind = "") {
  return make("span", `badge ${kind}`.trim(), label);
}

function renderUsers() {
  const root = $("#pageContent");
  root.replaceChildren();
  const heading = make("div", "page-heading");
  const copy = make("div");
  append(copy, make("h2", "", "User accounts"), make("p", "", "Review account health, daily usage, quota overrides, and separate profile/chat-sync consent."));
  append(heading, copy, makeButton("Refresh users", "button-quiet", () => loadUsers(state.userPagination.page, true).then(renderUsers).catch((e) => notify(e.message, "error"))));
  const toolbar = make("div", "toolbar");
  const toolbarLeft = make("div", "toolbar-left");
  const search = inputControl("search", state.userSearch, "Filter this page by name, email, or ID");
  search.className = "search-input";
  search.setAttribute("aria-label", "Filter users on this page");
  search.addEventListener("input", () => {
    state.userSearch = search.value;
    renderUsersTable();
  });
  append(toolbarLeft, search);
  const toolbarRight = make("div", "toolbar-right");
  append(toolbarRight, make("span", "field-hint", `Usage day (UTC): ${safeText(state.usageDay)}`));
  append(toolbar, toolbarLeft, toolbarRight);
  const card = make("section", "table-card");
  const head = make("header", "table-head");
  const headCopy = make("div");
  append(headCopy, make("h3", "", "Registered users"), make("p", "", "Admin-only data returned by the protected user-list function."));
  append(head, headCopy);
  const tableWrap = make("div", "table-wrap");
  const table = make("table");
  const thead = make("thead");
  const headerRow = make("tr");
  for (const label of ["Account", "Status / consent", "Usage today", "Last sign-in", "Actions"]) {
    const th = make("th", "", label);
    if (label === "Actions") th.classList.add("table-actions-heading");
    headerRow.append(th);
  }
  thead.append(headerRow);
  const tbody = make("tbody");
  tbody.id = "usersTableBody";
  append(table, thead, tbody);
  tableWrap.append(table);
  const foot = make("footer", "table-foot");
  foot.id = "usersTableFoot";
  append(card, head, tableWrap, foot);
  append(root, heading, toolbar, card);
  renderUsersTable();
}

function renderUsersTable() {
  const tbody = $("#usersTableBody");
  const foot = $("#usersTableFoot");
  if (!tbody || !foot) return;
  tbody.replaceChildren();
  const query = state.userSearch.trim().toLowerCase();
  const filtered = state.users.filter((user) => {
    if (!query) return true;
    return [user.email, user.profile?.display_name, user.id]
      .some((value) => String(value ?? "").toLowerCase().includes(query));
  });
  if (!filtered.length) {
    const row = make("tr");
    const cell = make("td");
    cell.colSpan = 5;
    const empty = make("div", "empty-state");
    append(empty, make("div", "", null));
    append(empty.firstElementChild, make("strong", "", query ? "No matching users on this page" : "No users found"), make("p", "", "Try another filter or refresh the user list."));
    cell.append(empty);
    row.append(cell);
    tbody.append(row);
  }
  for (const user of filtered) tbody.append(makeUserRow(user));

  const pagination = state.userPagination;
  foot.replaceChildren();
  const total = pagination.total === null ? "Total unavailable" : `${compactNumber(pagination.total)} total`;
  append(foot, make("span", "", `Page ${pagination.page} · ${filtered.length} shown · ${total}`));
  const controls = make("div", "pagination");
  const previous = makeButton("← Previous", "button-quiet button-small", async () => {
    if (pagination.page <= 1) return;
    try { await loadUsers(pagination.page - 1, true); renderUsers(); }
    catch (error) { notify(error.message, "error"); }
  }, { disabled: pagination.page <= 1 });
  const next = makeButton("Next →", "button-quiet button-small", async () => {
    if (!pagination.next_page) return;
    try { await loadUsers(pagination.next_page, true); renderUsers(); }
    catch (error) { notify(error.message, "error"); }
  }, { disabled: !pagination.next_page });
  append(controls, previous, next);
  foot.append(controls);
}

function makeUserRow(user) {
  const row = make("tr");
  const account = make("td");
  const displayName = user.profile?.display_name;
  append(account,
    make("span", "cell-primary", safeText(displayName || user.email, "Unknown user")),
    make("span", "cell-secondary", safeText(user.email)),
  );
  const status = make("td");
  const adminStatus = user.admin_state?.status === "suspended" ? "suspended" : "active";
  append(status, badge(adminStatus === "suspended" ? "Suspended" : "Active", adminStatus === "suspended" ? "badge-danger" : "badge-good"));
  const profileConsent = user.profile?.cloud_sync_enabled === true;
  const chatConsent = user.profile?.chat_sync_enabled === true;
  const consents = make("div", "catalog-meta");
  append(consents,
    badge(profileConsent ? "Profile sync on" : "Profile sync off", profileConsent ? "badge-indigo" : ""),
    badge(chatConsent ? "Chat sync on" : "Chat sync off", chatConsent ? "badge-good" : ""),
  );
  status.append(consents);
  const usage = user.usage_today ?? {};
  const usageCell = make("td");
  append(usageCell,
    make("span", "cell-primary", `${compactNumber(usage.requests)} requests`),
    make("span", "cell-secondary", `${compactNumber(Number(usage.input_tokens ?? 0) + Number(usage.output_tokens ?? 0))} tokens`),
  );
  const lastSignIn = make("td", "", dateLabel(user.last_sign_in_at));
  const actions = make("td");
  const actionWrap = make("div", "cell-actions");
  append(actionWrap,
    makeButton("Manage", "button-quiet button-small", () => openUserEditor(user)),
    makeButton("Delete", "button-outline button-small", () => deleteUser(user), {
      disabled: user.id === state.session?.user?.id,
      title: user.id === state.session?.user?.id ? "An administrator cannot delete their own account." : "Permanently delete this account and its stored data",
    }),
  );
  actions.append(actionWrap);
  append(row, account, status, usageCell, lastSignIn, actions);
  return row;
}

function nullableNumber(value, fieldName, maximum = Number.MAX_SAFE_INTEGER) {
  const normalized = String(value ?? "").trim();
  if (!normalized) return null;
  const number = Number(normalized);
  if (!Number.isSafeInteger(number) || number < 0 || number > maximum) {
    throw new Error(`${fieldName} must be a non-negative whole number, or blank for no override.`);
  }
  return number;
}

function cleanOptionalText(value, fieldName, maxLength = 256) {
  const normalized = String(value ?? "").trim();
  if (normalized.length > maxLength || /[\u0000-\u001f\u007f]/.test(normalized)) {
    throw new Error(`${fieldName} is too long or contains invalid characters.`);
  }
  return normalized || null;
}

function validBaseUrl(value, fieldName) {
  const normalized = String(value ?? "").trim();
  if (!normalized) return null;
  let url;
  try { url = new URL(normalized); } catch { throw new Error(`${fieldName} must be a valid HTTPS base URL.`); }
  if (url.protocol !== "https:" || !url.hostname || url.username || url.password || url.search || url.hash) {
    throw new Error(`${fieldName} must be a credential-free HTTPS URL without query or fragment.`);
  }
  return normalized.replace(/\/+$/, "");
}

function validSecretName(value, fieldName) {
  const normalized = String(value ?? "").trim();
  if (!normalized) return null;
  if (normalized.length > 128 || !normalized.includes("_") || !/^[A-Z_][A-Z0-9_]*$/.test(normalized)) {
    throw new Error(`${fieldName} must be an uppercase Supabase secret variable name such as OPENAI_API_KEY, never a key value.`);
  }
  return normalized;
}

function storedSecretName(value) {
  const normalized = String(value ?? "").trim();
  return normalized.length <= 128 && normalized.includes("_") && /^[A-Z_][A-Z0-9_]*$/.test(normalized)
    ? normalized
    : "";
}

function storedHttpsUrl(value, fieldName = "URL") {
  try { return validBaseUrl(value, fieldName) ?? ""; }
  catch { return ""; }
}

function visibleHeaderSchema(value) {
  if (!Array.isArray(value)) return [];
  return value.slice(0, 32).map((item) => {
    if (!item || typeof item !== "object" || Array.isArray(item)) return null;
    const name = String(item.name ?? item.key ?? item.header ?? "").trim();
    if (!name || !HEADER_NAME.test(name)) return null;
    return {
      name,
      ...(typeof item.label === "string" && item.label.length <= 128 ? { label: item.label } : {}),
      ...(typeof item.description === "string" && item.description.length <= 240 ? { description: item.description } : {}),
      required: item.required !== false,
    };
  }).filter(Boolean);
}

function openUserEditor(user) {
  const current = user.admin_state ?? {};
  const form = make("form", "dialog-body");
  const status = selectControl([
    { value: "active", label: "Active" },
    { value: "suspended", label: "Suspended" },
  ], current.status === "suspended" ? "suspended" : "active");
  const reason = textArea(current.reason ?? "", "Optional suspension note", 3);
  const requestLimit = inputControl("number", current.daily_request_limit ?? "", "No override");
  requestLimit.min = "0";
  const tokenLimit = inputControl("number", current.daily_token_limit ?? "", "No override");
  tokenLimit.min = "0";
  const chatModel = inputControl("text", current.override_chat_model ?? "", "provider:model-id");
  const chatBase = inputControl("url", storedHttpsUrl(current.override_chat_base_url, "Chat base URL"), "https://provider.example/v1");
  const chatSecret = inputControl("text", storedSecretName(current.override_chat_api_key_secret), "OPENAI_API_KEY");
  chatSecret.autocomplete = "off";
  const agentModel = inputControl("text", current.override_agent_model ?? "", "provider:model-id");
  const agentBase = inputControl("url", storedHttpsUrl(current.override_agent_base_url, "Agent base URL"), "https://provider.example/v1");
  const agentSecret = inputControl("text", storedSecretName(current.override_agent_api_key_secret), "OPENAI_API_KEY");
  agentSecret.autocomplete = "off";

  append(form,
    make("p", "form-section-title", "Account access"),
    field("Status", status),
    field("Admin note / suspension reason", reason, "Shown in admin tools only; max 1,000 characters.", "span-two"),
    make("p", "form-section-title", "Daily quota overrides"),
    field("Daily request limit", requestLimit, "Blank uses the global default."),
    field("Daily token limit", tokenLimit, "Blank uses the global default."),
    make("p", "form-section-title", "Optional per-user model routing"),
    field("Chat model", chatModel, "Identifier only; for example provider:model-id."),
    field("Chat base URL", chatBase, "Credential-free HTTPS URL."),
    field("Chat secret variable name", chatSecret, "Name in Supabase Edge Function secrets—not the key value."),
    field("Agent model", agentModel, "Identifier only; for example provider:model-id."),
    field("Agent base URL", agentBase, "Credential-free HTTPS URL."),
    field("Agent secret variable name", agentSecret, "Name in Supabase Edge Function secrets—not the key value."),
  );
  const actions = make("div", "dialog-actions");
  const deleteAction = makeButton("Delete account…", "button-outline button-small", () => {
    $("#editorDialog").close();
    deleteUser(user);
  }, { disabled: user.id === state.session?.user?.id });
  const right = make("div", "dialog-actions-right");
  const cancel = makeButton("Cancel", "button-quiet", () => $("#editorDialog").close());
  const save = makeButton("Save changes", "button-primary", null, { type: "submit" });
  append(right, cancel, save);
  append(actions, deleteAction, right);
  form.append(actions);
  form.addEventListener("submit", async (event) => {
    event.preventDefault();
    removeDialogError(form);
    save.disabled = true;
    save.textContent = "Saving…";
    try {
      const payload = {
        target_user_id: user.id,
        status: status.value,
        reason: cleanOptionalText(reason.value, "Reason", 1000),
        daily_request_limit: nullableNumber(requestLimit.value, "Daily request limit", 2_147_483_647),
        daily_token_limit: nullableNumber(tokenLimit.value, "Daily token limit"),
        override_chat_model: cleanOptionalText(chatModel.value, "Chat model"),
        override_chat_base_url: validBaseUrl(chatBase.value, "Chat base URL"),
        override_chat_api_key_secret: validSecretName(chatSecret.value, "Chat secret name"),
        override_agent_model: cleanOptionalText(agentModel.value, "Agent model"),
        override_agent_base_url: validBaseUrl(agentBase.value, "Agent base URL"),
        override_agent_api_key_secret: validSecretName(agentSecret.value, "Agent secret name"),
      };
      await functionCall("admin-suspend-user", payload);
      $("#editorDialog").close();
      notify("User settings saved and recorded in the admin audit log.");
      await loadUsers(state.userPagination.page, true);
      renderUsers();
    } catch (error) {
      showDialogError(form, error.message);
    } finally {
      save.disabled = false;
      save.textContent = "Save changes";
    }
  });
  openDialog("Manage user", `${safeText(user.email)} · ${user.id}`, form);
}

async function deleteUser(user) {
  if (user.id === state.session?.user?.id) {
    notify("The current administrator account cannot be deleted here.", "error");
    return;
  }
  const label = user.email || user.id;
  if (!window.confirm(`Permanently delete ${label}? This removes the Auth account and its stored Trio data. This cannot be undone.`)) return;
  try {
    const result = await functionCall("admin-delete-user-data", { target_user_id: user.id });
    notify(`Account deleted. ${compactNumber(result?.storage_objects_deleted)} stored file(s) removed.`);
    await loadUsers(state.userPagination.page, true);
    if (!state.users.length && state.userPagination.page > 1) {
      await loadUsers(state.userPagination.page - 1, true);
    }
    renderUsers();
  } catch (error) {
    notify(error.message, "error");
  }
}

function renderModels() {
  const root = $("#pageContent");
  root.replaceChildren();
  const heading = make("div", "page-heading");
  const copy = make("div");
  append(copy, make("h2", "", "Model catalog"), make("p", "", "Control the model identifiers available to Trio. API key values remain in Supabase Edge Function secrets."));
  append(heading, copy, makeButton("Add model", "button-primary", () => openModelEditor(null)));
  const toolbar = make("div", "toolbar");
  const search = inputControl("search", state.modelSearch ?? "", "Filter by provider or model ID");
  search.className = "search-input";
  search.addEventListener("input", () => { state.modelSearch = search.value; renderModelList(); });
  const left = make("div", "toolbar-left");
  append(left, search, make("span", "field-hint", `${state.models.length} catalog entries`));
  append(toolbar, left, make("div", "toolbar-right", null));
  const list = make("div", "model-list");
  list.id = "modelList";
  append(root, heading, toolbar, list);
  renderModelList();
}

function renderModelList() {
  const root = $("#modelList");
  if (!root) return;
  root.replaceChildren();
  const query = String(state.modelSearch ?? "").trim().toLowerCase();
  const rows = state.models.filter((model) => !query ||
    `${model.provider} ${model.model_id} ${model.display_name} ${model.notes ?? ""}`.toLowerCase().includes(query));
  if (!rows.length) {
    const empty = make("div", "empty-state");
    const inner = make("div");
    append(inner, make("strong", "", query ? "No matching models" : "No models configured"), make("p", "", "Add a catalog entry or fetch the available IDs from a configured provider endpoint."));
    empty.append(inner);
    root.append(empty);
    return;
  }
  for (const model of rows) {
    const card = make("article", "catalog-card");
    const copy = make("div", "catalog-copy");
    append(copy,
      make("h3", "", safeText(model.display_name || model.model_id)),
      make("p", "catalog-code", `${safeText(model.provider)} · ${safeText(model.model_id)}`),
    );
    const meta = make("div", "catalog-meta");
    append(meta,
      badge(safeText(model.role, "both"), "badge-indigo"),
      badge(model.enabled ? "Enabled" : "Disabled", model.enabled ? "badge-good" : ""),
      badge(model.api_key_secret ? "Secret name set" : "Default secret", ""),
      model.base_url ? badge("Custom endpoint", "") : null,
    );
    copy.append(meta);
    if (model.notes) copy.append(make("p", "", model.notes));
    const actions = make("div", "catalog-actions");
    append(actions,
      makeButton("Edit", "button-quiet button-small", () => openModelEditor(model)),
      makeButton("Delete", "button-outline button-small", () => deleteModel(model)),
    );
    append(card, copy, actions);
    root.append(card);
  }
}

function openModelEditor(model) {
  const form = make("form", "dialog-body");
  const provider = inputControl("text", model?.provider ?? "openai", "openai");
  provider.maxLength = 64;
  const modelId = inputControl("text", model?.model_id ?? "", "gpt-4o-mini");
  modelId.maxLength = 256;
  modelId.autocomplete = "off";
  const displayName = inputControl("text", model?.display_name ?? "", "OpenAI GPT-4o mini");
  displayName.maxLength = 256;
  const role = selectControl([
    { value: "both", label: "Chat and agent" },
    { value: "chat", label: "Chat only" },
    { value: "agent", label: "Agent only" },
  ], model?.role ?? "both");
  const baseUrl = inputControl("url", storedHttpsUrl(model?.base_url, "Custom base URL"), "https://api.example.com/v1");
  const secretName = inputControl("text", storedSecretName(model?.api_key_secret), "OPENAI_API_KEY");
  secretName.autocomplete = "off";
  const order = inputControl("number", model?.sort_order ?? 0, "0");
  order.min = "0";
  const notes = textArea(model?.notes ?? "", "Optional admin note", 3);
  const enabled = checkboxField("Enabled for Trio clients", model?.enabled ?? false);

  const fields = make("div", "form-grid");
  append(fields,
    field("Provider key", provider, "For example: openai, anthropic, google."),
    field("Role", role),
    field("Model ID", modelId, "Identifier only; no API key values.", "span-two"),
    field("Display name", displayName),
    field("Sort order", order),
    field("Custom base URL", baseUrl, "Optional credential-free HTTPS endpoint.", "span-two"),
    field("Supabase secret variable name", secretName, "A name such as OPENAI_API_KEY—not the value. The value stays in Supabase." , "span-two"),
    field("Admin notes", notes, "Optional; visible only in this catalog.", "span-two"),
  );
  const fetchSection = make("div", "panel-body model-fetch-section");
  const fetchRow = make("div", "inline-tool");
  const fetchButton = makeButton("Fetch model IDs", "button-quiet button-small", null);
  const fetchStatus = make("span", "inline-result", "The Edge Function uses the secret name above; the provider key value is never returned.");
  const discovered = selectControl([{ value: "", label: "Choose a fetched model ID…" }], "");
  discovered.hidden = true;
  discovered.addEventListener("change", () => {
    const selected = state.fetchedModels?.find((entry) => entry.id === discovered.value);
    if (selected) {
      modelId.value = selected.id;
      if (!displayName.value) displayName.value = selected.label;
    }
  });
  fetchButton.addEventListener("click", async () => {
    fetchButton.disabled = true;
    fetchButton.textContent = "Fetching…";
    fetchStatus.textContent = "Contacting the protected model-list function…";
    try {
      const endpoint = validBaseUrl(baseUrl.value, "Custom base URL");
      if (!endpoint) throw new Error("Enter a custom base URL before fetching model IDs.");
      const secret = validSecretName(secretName.value, "Supabase secret variable name");
      const response = await functionCall("admin-fetch-models", { base_url: endpoint, api_key_secret: secret || "OPENAI_API_KEY" });
      state.fetchedModels = Array.isArray(response?.models) ? response.models : [];
      discovered.replaceChildren();
      discovered.append(new Option("Choose a fetched model ID…", ""));
      for (const entry of state.fetchedModels) discovered.append(new Option(`${entry.label} · ${entry.id}`, entry.id));
      discovered.hidden = state.fetchedModels.length === 0;
      fetchStatus.textContent = `${state.fetchedModels.length} model ID(s) returned. No provider key value was exposed.`;
      if (state.fetchedModels.length === 1) {
        modelId.value = state.fetchedModels[0].id;
        if (!displayName.value) displayName.value = state.fetchedModels[0].label;
      }
    } catch (error) {
      fetchStatus.textContent = error.message;
    } finally {
      fetchButton.disabled = false;
      fetchButton.textContent = "Fetch model IDs";
    }
  });
  append(fetchRow, fetchButton, discovered, fetchStatus);
  append(fetchSection, fetchRow);
  const enabledWrap = make("div", "span-two");
  enabledWrap.append(enabled.wrapper);
  const actions = dialogActions(model ? "Save model" : "Add model", () => $("#editorDialog").close());
  append(form,
    make("p", "form-section-title", "Model details"),
    fields,
    enabledWrap,
    fetchSection,
    actions,
  );
  form.addEventListener("submit", async (event) => {
    event.preventDefault();
    removeDialogError(form);
    const save = $(".button-primary", form);
    save.disabled = true;
    save.textContent = "Saving…";
    try {
      const providerKey = provider.value.trim().toLowerCase();
      const id = modelId.value.trim();
      const label = displayName.value.trim() || id;
      if (!/^[a-z0-9][a-z0-9_-]{0,63}$/.test(providerKey)) throw new Error("Provider must use letters, numbers, underscores, or hyphens.");
      if (!id || id.length > 256 || /[\u0000-\u001f\u007f]/.test(id)) throw new Error("Enter a valid model ID (up to 256 characters).");
      const sortOrder = Number(order.value || 0);
      if (!Number.isSafeInteger(sortOrder) || sortOrder < 0 || sortOrder > 2_147_483_647) throw new Error("Sort order must be a non-negative whole number.");
      const endpoint = validBaseUrl(baseUrl.value, "Custom base URL") ?? "";
      const secret = validSecretName(secretName.value, "Supabase secret variable name") ?? "";
      const payload = {
        provider: providerKey,
        model_id: id,
        display_name: label,
        role: role.value,
        enabled: enabled.input.checked,
        sort_order: sortOrder,
        notes: cleanOptionalText(notes.value, "Notes", 2000) ?? "",
        base_url: endpoint,
        api_key_secret: secret,
      };
      if (model?.id) {
        await restCall("model_catalog", { method: "PATCH", query: { id: `eq.${model.id}` }, body: payload, prefer: "return=minimal" });
      } else {
        await restCall("model_catalog", { method: "POST", query: { on_conflict: "provider,model_id" }, body: payload, prefer: "resolution=merge-duplicates,return=minimal" });
      }
      const auditOk = await recordAudit(model ? "model_catalog.update" : "model_catalog.create", "model", `${providerKey}:${id}`, Object.keys(payload));
      $("#editorDialog").close();
      await loadModels(true);
      renderModels();
      notify(auditOk ? "Model catalog saved." : "Model catalog saved, but the audit event could not be written.", auditOk ? "success" : "warn");
    } catch (error) {
      showDialogError(form, error.message);
    } finally {
      save.disabled = false;
      save.textContent = model ? "Save model" : "Add model";
    }
  });
  openDialog(model ? "Edit model" : "Add model", "Catalog metadata only. Provider credentials remain in Supabase secrets.", form);
}

function dialogActions(primaryLabel, onCancel) {
  const actions = make("div", "dialog-actions");
  const right = make("div", "dialog-actions-right");
  append(right,
    makeButton("Cancel", "button-quiet", onCancel),
    makeButton(primaryLabel, "button-primary", null, { type: "submit" }),
  );
  actions.append(right);
  return actions;
}

async function deleteModel(model) {
  if (!window.confirm(`Delete model ${model.provider}:${model.model_id} from the catalog?`)) return;
  try {
    await restCall("model_catalog", { method: "DELETE", query: { id: `eq.${model.id}` }, prefer: "return=minimal" });
    const auditOk = await recordAudit("model_catalog.delete", "model", `${model.provider}:${model.model_id}`, ["deleted"]);
    await loadModels(true);
    renderModels();
    notify(auditOk ? "Model removed from the catalog." : "Model removed, but the audit event could not be written.", auditOk ? "success" : "warn");
  } catch (error) { notify(error.message, "error"); }
}

function renderConnectors() {
  const root = $("#pageContent");
  root.replaceChildren();
  const heading = make("div", "page-heading");
  const copy = make("div");
  append(copy, make("h2", "", "Connector marketplace"), make("p", "", "Curate connector metadata and auth requirements. Store header names/schema only—never credential values."));
  append(heading, copy, makeButton("Add connector", "button-primary", () => openConnectorEditor(null)));
  const toolbar = make("div", "toolbar");
  const search = inputControl("search", state.connectorSearch ?? "", "Filter by name, slug, or category");
  search.className = "search-input";
  search.addEventListener("input", () => { state.connectorSearch = search.value; renderConnectorList(); });
  const left = make("div", "toolbar-left");
  append(left, search, make("span", "field-hint", `${state.connectors.length} marketplace entries`));
  append(toolbar, left);
  const list = make("div", "connector-list");
  list.id = "connectorList";
  append(root, heading, toolbar, list);
  renderConnectorList();
}

function renderConnectorList() {
  const root = $("#connectorList");
  if (!root) return;
  root.replaceChildren();
  const query = String(state.connectorSearch ?? "").trim().toLowerCase();
  const rows = state.connectors.filter((connector) => !query ||
    `${connector.name} ${connector.slug} ${connector.category} ${connector.kind}`.toLowerCase().includes(query));
  if (!rows.length) {
    const empty = make("div", "empty-state");
    const inner = make("div");
    append(inner, make("strong", "", query ? "No matching connectors" : "Marketplace is empty"), make("p", "", "Add a connector to make it available to Trio clients."));
    empty.append(inner);
    root.append(empty);
    return;
  }
  for (const connector of rows) {
    const card = make("article", "catalog-card");
    const copy = make("div", "catalog-copy");
    append(copy,
      make("h3", "", safeText(connector.name)),
      make("p", "catalog-code", safeText(connector.slug)),
    );
    if (connector.description) copy.append(make("p", "", connector.description));
    const meta = make("div", "catalog-meta");
    append(meta,
      badge(safeText(connector.kind), "badge-indigo"),
      badge(`Auth: ${safeText(connector.auth_type, "none")}`),
      badge(connector.enabled ? "Enabled" : "Disabled", connector.enabled ? "badge-good" : ""),
      connector.featured ? badge("Featured", "badge-warn") : null,
      connector.category ? badge(safeText(connector.category)) : null,
      connector.min_app_version ? badge(`Min Trio ${connector.min_app_version}`) : null,
    );
    copy.append(meta);
    if (connector.kind === "mcp_remote" && connector.mcp_url) {
      copy.append(make("p", "catalog-code", "Remote endpoint configured · URL hidden"));
    }
    const actions = make("div", "catalog-actions");
    append(actions,
      makeButton("Edit", "button-quiet button-small", () => openConnectorEditor(connector)),
      makeButton("Delete", "button-outline button-small", () => deleteConnector(connector)),
    );
    append(card, copy, actions);
    root.append(card);
  }
}

const HEADER_NAME = /^[!#$%&'*+.^_`|~0-9A-Za-z-]+$/;
const RESERVED_HEADERS = new Set([
  "accept", "accept-encoding", "connection", "content-length", "content-type", "cookie",
  "host", "origin", "proxy-authenticate", "proxy-authorization", "referer", "set-cookie",
  "te", "trailer", "transfer-encoding", "upgrade",
]);

function validateHeaderSchema(raw) {
  let parsed;
  try { parsed = JSON.parse(raw); } catch { throw new Error("Header schema must be valid JSON."); }
  if (!Array.isArray(parsed) || parsed.length > 32) throw new Error("Header schema must be an array with no more than 32 fields.");
  const names = new Set();
  return parsed.map((fieldValue, index) => {
    if (!fieldValue || typeof fieldValue !== "object" || Array.isArray(fieldValue)) {
      throw new Error(`Header field ${index + 1} must be an object with a name.`);
    }
    const allowed = new Set(["name", "label", "description", "required"]);
    if (Object.keys(fieldValue).some((key) => !allowed.has(key))) {
      throw new Error(`Header field ${index + 1} may contain only name, label, description, and required. Never put a value or credential in the catalog.`);
    }
    const name = String(fieldValue.name ?? "").trim();
    const lower = name.toLowerCase();
    if (!name || name.length > 128 || !HEADER_NAME.test(name) || RESERVED_HEADERS.has(lower) ||
        lower.startsWith("sec-") || lower.startsWith("proxy-") || names.has(lower)) {
      throw new Error(`Header field ${index + 1} has an invalid or duplicate header name.`);
    }
    names.add(lower);
    const label = String(fieldValue.label ?? "").trim().slice(0, 128);
    const description = String(fieldValue.description ?? "").trim().slice(0, 240);
    return { name, ...(label ? { label } : {}), ...(description ? { description } : {}), required: fieldValue.required !== false };
  });
}

function safeMcpEndpoint(value) {
  const raw = String(value ?? "").trim();
  let url;
  try { url = new URL(raw); } catch { throw new Error("Remote MCP endpoint must be a valid HTTPS URL."); }
  const host = url.hostname.toLowerCase().replace(/\.$/, "");
  const isIp = host.startsWith("[") || /^\d{1,3}(?:\.\d{1,3}){3}$/.test(host);
  const isLocal = host === "localhost" || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal");
  if (url.protocol !== "https:" || !host || url.username || url.password || url.search || url.hash || isIp || isLocal) {
    throw new Error("Remote MCP endpoint must use a public HTTPS hostname and contain no credentials, query, or fragment.");
  }
  return url.toString();
}

function storedMcpEndpoint(value) {
  try { return value ? safeMcpEndpoint(value) : ""; }
  catch { return ""; }
}

function openConnectorEditor(connector) {
  const form = make("form", "dialog-body");
  const slug = inputControl("text", connector?.slug ?? "", "google-workspace");
  slug.maxLength = 64;
  slug.autocomplete = "off";
  const name = inputControl("text", connector?.name ?? "", "Google Workspace");
  name.maxLength = 160;
  const category = inputControl("text", connector?.category ?? "", "productivity");
  category.maxLength = 64;
  const kind = selectControl([
    { value: "builtin_google", label: "Built-in Google" },
    { value: "builtin_microsoft", label: "Built-in Microsoft" },
    { value: "builtin_local", label: "Built-in local" },
    { value: "mcp_remote", label: "Remote MCP" },
  ], connector?.kind ?? "mcp_remote");
  const authType = selectControl([
    { value: "none", label: "No auth" },
    { value: "header", label: "Custom headers" },
    { value: "bearer", label: "Bearer / Authorization header" },
    { value: "oauth_google", label: "Google OAuth" },
    { value: "oauth_microsoft", label: "Microsoft OAuth" },
  ], connector?.auth_type ?? "none");
  let storedEndpoint = "";
  try { if (connector?.mcp_url) storedEndpoint = safeMcpEndpoint(connector.mcp_url); } catch { /* Never expose an unsafe stored URL in the editor. */ }
  const endpoint = inputControl("url", storedEndpoint, "https://mcp.example.com/mcp");
  const description = textArea(connector?.description ?? "", "Short marketplace description", 3);
  const iconUrl = inputControl("url", storedHttpsUrl(connector?.icon_url, "Icon URL"), "https://cdn.example.com/icon.png");
  const minimumVersion = inputControl("text", connector?.min_app_version ?? "", "0.1.0");
  minimumVersion.maxLength = 64;
  const order = inputControl("number", connector?.sort_order ?? 0, "0");
  order.min = "0";
  const schema = textArea(JSON.stringify(visibleHeaderSchema(connector?.header_schema), null, 2), '[{"name":"Authorization","label":"Bearer token","required":true}]', 6);
  schema.className = "mono";
  const enabled = checkboxField("Available to Trio users", connector?.enabled ?? true);
  const featured = checkboxField("Feature in the marketplace", connector?.featured ?? false);

  const fields = make("div", "form-grid");
  append(fields,
    field("Connector slug", slug, "Lowercase letters, numbers, and hyphens."),
    field("Display name", name),
    field("Category", category),
    field("Connector kind", kind),
    field("Auth type", authType),
    field("Minimum Trio version", minimumVersion),
    field("Remote MCP endpoint", endpoint, "Required for remote MCP. Public HTTPS only; no URL credentials or query string.", "span-two"),
    field("Description", description, "Do not include credentials or private information.", "span-two"),
    field("Icon URL", iconUrl, "Optional HTTPS image URL. The panel does not load marketplace images.", "span-two"),
    field("Header schema (JSON)", schema, "Names and labels only. Credential values are entered and stored on the user's device, never in this catalog.", "span-two"),
    field("Sort order", order),
  );
  const switches = make("div", "form-grid");
  const enabledWrap = make("div");
  enabledWrap.append(enabled.wrapper);
  const featuredWrap = make("div");
  featuredWrap.append(featured.wrapper);
  append(switches, enabledWrap, featuredWrap);
  const actions = dialogActions(connector ? "Save connector" : "Add connector", () => $("#editorDialog").close());
  append(form,
    make("p", "form-section-title", "Marketplace details"),
    fields,
    switches,
    actions,
  );
  form.addEventListener("submit", async (event) => {
    event.preventDefault();
    removeDialogError(form);
    const save = $(".button-primary", form);
    save.disabled = true;
    save.textContent = "Saving…";
    try {
      const connectorSlug = slug.value.trim().toLowerCase();
      if (!/^[a-z0-9][a-z0-9-]{0,63}$/.test(connectorSlug)) throw new Error("Connector slug must use lowercase letters, numbers, and hyphens.");
      const connectorName = name.value.trim();
      if (!connectorName || connectorName.length > 160) throw new Error("Enter a connector display name.");
      const categoryValue = category.value.trim().toLowerCase();
      if (!/^[a-z0-9][a-z0-9_-]{0,63}$/.test(categoryValue)) throw new Error("Category must use lowercase letters, numbers, underscores, or hyphens.");
      const expectedAuthByKind = {
        builtin_google: "oauth_google",
        builtin_microsoft: "oauth_microsoft",
        builtin_local: "none",
      };
      if (expectedAuthByKind[kind.value] && authType.value !== expectedAuthByKind[kind.value]) {
        throw new Error(`${kind.value} connectors must use ${expectedAuthByKind[kind.value]} authentication.`);
      }
      if (kind.value === "mcp_remote" && !["none", "header", "bearer"].includes(authType.value)) {
        throw new Error("Remote MCP connectors support only no-auth, custom-header, or bearer authentication.");
      }
      const orderValue = Number(order.value || 0);
      if (!Number.isSafeInteger(orderValue) || orderValue < 0 || orderValue > 2_147_483_647) throw new Error("Sort order must be a non-negative whole number.");
      const endpointValue = kind.value === "mcp_remote" ? safeMcpEndpoint(endpoint.value) : null;
      const iconValue = iconUrl.value.trim() ? validBaseUrl(iconUrl.value, "Icon URL") : null;
      const schemaValue = validateHeaderSchema(schema.value || "[]");
      if (kind.value === "mcp_remote" && ["header", "bearer"].includes(authType.value) && schemaValue.length === 0) {
        throw new Error("Header and bearer auth require at least one declared header name.");
      }
      const payload = {
        slug: connectorSlug,
        name: connectorName,
        description: cleanOptionalText(description.value, "Description", 2000),
        category: categoryValue,
        icon_url: iconValue,
        kind: kind.value,
        mcp_url: endpointValue,
        auth_type: authType.value,
        header_schema: schemaValue,
        enabled: enabled.input.checked,
        featured: featured.input.checked,
        sort_order: orderValue,
        min_app_version: cleanOptionalText(minimumVersion.value, "Minimum app version", 64),
      };
      if (connector?.id) {
        await restCall("connector_catalog", { method: "PATCH", query: { id: `eq.${connector.id}` }, body: payload, prefer: "return=minimal" });
      } else {
        await restCall("connector_catalog", { method: "POST", body: payload, prefer: "return=minimal" });
      }
      const auditOk = await recordAudit(connector ? "connector_catalog.update" : "connector_catalog.create", "connector", connectorSlug, Object.keys(payload));
      $("#editorDialog").close();
      await loadConnectors(true);
      renderConnectors();
      notify(auditOk ? "Connector marketplace entry saved." : "Connector saved, but the audit event could not be written.", auditOk ? "success" : "warn");
    } catch (error) {
      showDialogError(form, error.message);
    } finally {
      save.disabled = false;
      save.textContent = connector ? "Save connector" : "Add connector";
    }
  });
  openDialog(connector ? "Edit connector" : "Add connector", "Public connector metadata only. Never paste a token, API key, password, or header value into this form.", form);
}

async function deleteConnector(connector) {
  if (!window.confirm(`Remove ${connector.name} from the connector marketplace? User enablement rows will be removed by the database relationship.`)) return;
  try {
    await restCall("connector_catalog", { method: "DELETE", query: { id: `eq.${connector.id}` }, prefer: "return=minimal" });
    const auditOk = await recordAudit("connector_catalog.delete", "connector", connector.slug, ["deleted"]);
    await loadConnectors(true);
    renderConnectors();
    notify(auditOk ? "Connector removed from the marketplace." : "Connector removed, but the audit event could not be written.", auditOk ? "success" : "warn");
  } catch (error) { notify(error.message, "error"); }
}

async function refreshView() {
  try {
    if (state.view === "overview") {
      await Promise.all([loadUsers(1, true), loadModels(true), loadConnectors(true)]);
    } else if (state.view === "users") {
      await loadUsers(state.userPagination.page, true);
    } else if (state.view === "models") {
      await loadModels(true);
    } else if (state.view === "connectors") {
      await loadConnectors(true);
    }
    await renderCurrentView();
    notify("Workspace data refreshed.");
  } catch (error) { notify(error.message, "error"); }
}

async function login(event) {
  event.preventDefault();
  setLoginError("");
  const submit = $("#loginButton");
  submit.disabled = true;
  submit.firstElementChild.textContent = "Verifying credentials…";
  try {
    persistConfig(currentConfig());
    const email = $("#email").value.trim();
    const password = $("#password").value;
    if (!email || !password) throw new Error("Enter your administrator email and password.");
    const session = await postAuth("/auth/v1/token?grant_type=password", { email, password });
    persistSession({
      ...session,
      expires_at: session.expires_at ?? Math.floor(Date.now() / 1000) + Number(session.expires_in ?? 3600),
    });
    await checkAdmin();
    $("#password").value = "";
    state.view = "overview";
    state.loaded = { users: false, models: false, connectors: false };
    showApp();
  } catch (error) {
    localSignOut();
    setLoginError(error.message);
  } finally {
    submit.disabled = false;
    submit.firstElementChild.textContent = "Sign in securely";
  }
}

async function restoreAdminSession() {
  if (!state.config || !state.session?.access_token) return;
  $("#projectUrl").value = state.config.projectUrl ?? "";
  $("#publishableKey").value = state.config.publishableKey ?? "";
  try {
    await accessToken();
    await checkAdmin();
    showApp();
  } catch {
    localSignOut();
  }
}

async function signOut() {
  try {
    if (state.session?.access_token) {
      await fetch(authEndpoint("/auth/v1/logout"), {
        method: "POST",
        headers: {
          apikey: state.config.publishableKey,
          Authorization: `Bearer ${state.session.access_token}`,
        },
        credentials: "omit",
        redirect: "error",
      });
    }
  } catch { /* Local sign-out still clears the session. */ }
  localSignOut();
  setLoginError("");
}

$("#loginForm").addEventListener("submit", login);
$("#logoutButton").addEventListener("click", signOut);
$("#refreshButton").addEventListener("click", refreshView);
$("#menuButton").addEventListener("click", () => $("#sidebar").classList.toggle("is-open"));
for (const button of document.querySelectorAll("[data-view]")) {
  button.addEventListener("click", () => navigate(button.dataset.view));
}
$("#editorDialog").addEventListener("click", (event) => {
  if (event.target === $("#editorDialog")) $("#editorDialog").close();
});

if (state.config) {
  $("#projectUrl").value = state.config.projectUrl ?? "";
  $("#publishableKey").value = state.config.publishableKey ?? "";
}
restoreAdminSession();
