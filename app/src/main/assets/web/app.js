(function () {
  'use strict';
  var B = document.body, ds = B.dataset;
  var page = ds.page || '', shareId = ds.shareId || '', owner = ds.owner || 'the owner';
  var curPath = ds.path || '/', folderTitle = ds.folderTitle || ds.shareName || 'folder';
  var staticBase = ds.staticBase || '/_ps/static/v2.0.0';
  var canUpload = ds.canUpload === 'true', canModify = ds.canModify === 'true';
  var csrfEl = document.querySelector('meta[name="ps-csrf"]');
  var csrf = csrfEl ? csrfEl.getAttribute('content') || '' : '';
  function $(id) { return document.getElementById(id); }
  function esc(s) { return String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;'); }
  function human(n) {
    if (n == null || n < 0) return '';
    if (n < 1024) return n + ' B';
    if (n < 1048576) return (n / 1024).toFixed(1) + ' KB';
    if (n < 1073741824) return (n / 1048576).toFixed(1) + ' MB';
    return (n / 1073741824).toFixed(1) + ' GB';
  }
  function fmtDate(ms) {
    if (!ms) return '';
    try { return new Date(ms).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' }); } catch (e) { return ''; }
  }
  function fmtDur(ms) {
    if (!ms || ms <= 0) return '';
    var s = Math.floor(ms / 1000), m = Math.floor(s / 60), r = s % 60;
    return m + ':' + (r < 10 ? '0' : '') + r;
  }

  var CHUNK = 33554432, queue = [], active = 0, cancelled = false, collapsed = false, samples = [];
  var rKey = 'ps_resume_' + shareId;
  function getResumes() { try { return JSON.parse(localStorage.getItem(rKey) || '[]'); } catch (e) { return []; } }
  function setResumes(v) { try { localStorage.setItem(rKey, JSON.stringify(v)); } catch (e) {} }
  function saveResume(it) {
    var l = getResumes().filter(function (x) { return x.id !== it.id; });
    l.push({ id: it.id, name: it.file.name, size: it.file.size, lastModified: it.file.lastModified });
    setResumes(l);
  }
  function dropResume(id) { if (id) setResumes(getResumes().filter(function (x) { return x.id !== id; })); }
  function addSample(b) {
    var now = Date.now();
    samples.push({ t: now, b: b });
    while (samples.length && samples[0].t < now - 30000) samples.shift();
  }
  function rateBps() {
    if (samples.length < 2) return 0;
    var span = (samples[samples.length - 1].t - samples[0].t) / 1000;
    if (span <= 0.2) return 0;
    var sum = 0;
    for (var i = 0; i < samples.length; i++) sum += samples[i].b;
    return sum / span;
  }

  function updateUpSummary() {
    var total = queue.length, done = 0, rem = 0;
    for (var i = 0; i < total; i++) {
      if (queue[i].st === 'done') done++;
      else if (queue[i].st !== 'cancelled' && queue[i].st !== 'failed') rem += Math.max(0, queue[i].file.size - queue[i].off);
    }
    var sub = $('ps-up-sub'), title = $('ps-up-title');
    if (sub) {
      var txt = done + ' of ' + total + ' sent';
      var r = rateBps();
      if (done < total && r > 0 && rem > 0) {
        var mins = Math.max(1, Math.round(rem / r / 60));
        txt += '. About ' + mins + (mins === 1 ? ' minute left.' : ' minutes left.');
      }
      sub.textContent = txt;
    }
    if (title) title.textContent = done === total && total > 0 ? total + (total === 1 ? ' file uploaded' : ' files uploaded') : 'Uploading to ' + folderTitle;
    if (done === total && total > 0 && page === 'folder') {
      if ($('ps-up-foot')) $('ps-up-foot').hidden = true;
      window.setTimeout(function () { if ($('ps-upload-panel') && active === 0) $('ps-upload-panel').hidden = true; }, 6000);
      refreshList(true);
    }
  }

  function renderUpRow(it) {
    var list = $('ps-up-list');
    if (!list) return;
    if (!it.el) {
      var d = document.createElement('div');
      d.className = 'ps-up-row';
      d.innerHTML = '<div class="ps-up-row-top"><span class="ps-up-row-name">' + esc(it.file.name) + '</span><span class="ps-caption">' + esc(human(it.file.size)) + '</span></div><div class="ps-up-bar"><div class="ps-up-bar-fill"></div></div><div class="ps-up-status">Waiting</div>';
      list.appendChild(d);
      it.el = d;
    }
    var pct = it.file.size > 0 ? Math.min(100, Math.round((it.off / it.file.size) * 100)) : 100;
    it.el.querySelector('.ps-up-bar-fill').style.width = pct + '%';
    it.el.querySelector('.ps-up-bar').hidden = it.st === 'done' || it.st === 'waiting';
    var st = it.el.querySelector('.ps-up-status');
    st.className = 'ps-up-status';
    if (it.st === 'done') {
      st.className += ' is-done';
      if (it.finalName && it.finalName !== it.file.name) {
        st.textContent = page === 'dropbox' ? 'Renamed to ' + it.finalName + ', a file with that name was already there' : 'Saved as ' + it.finalName + ', that name was taken';
      } else {
        st.innerHTML = '<svg width="14" height="14" aria-hidden="true"><use href="' + staticBase + '/icons.svg#check"></use></svg> Sent';
      }
    } else if (it.st === 'uploading') {
      st.textContent = pct + (page === 'dropbox' ? '%. Picks up again if interrupted' : '%. Picks up again if the connection drops');
    } else if (it.st === 'failed') {
      st.className += ' is-err';
      st.innerHTML = 'Failed. <button type="button" class="ps-drop-link" style="font-size:12px">Try again</button>';
      st.querySelector('button').addEventListener('click', function () { it.st = 'waiting'; it.retries = 0; renderUpRow(it); pump(); });
    } else {
      st.textContent = it.st === 'cancelled' ? 'Cancelled' : 'Waiting';
    }
    updateUpSummary();
  }

  function enqueue(entries) {
    if (!canUpload || !entries || !entries.length) return;
    cancelled = false;
    if ($('ps-upload-panel')) $('ps-upload-panel').hidden = false;
    if ($('ps-up-foot')) $('ps-up-foot').hidden = false;
    if ($('ps-dropbox-list')) $('ps-dropbox-list').hidden = false;
    var saved = getResumes();
    for (var i = 0; i < entries.length; i++) {
      var e = entries[i], f = e.file || e, rel = e.relativeDir || '';
      if (!rel && f.webkitRelativePath) { var p = f.webkitRelativePath.lastIndexOf('/'); if (p > 0) rel = f.webkitRelativePath.slice(0, p); }
      var m = saved.find(function (s) { return s.name === f.name && s.size === f.size && s.lastModified === f.lastModified; });
      var it = { file: f, rel: rel, id: m ? m.id : null, off: 0, chunk: CHUNK, st: 'waiting', retries: 0, finalName: null, el: null };
      queue.push(it);
      renderUpRow(it);
    }
    pump();
  }

  function pump() {
    while (active < 3 && !cancelled) {
      var nx = queue.find(function (x) { return x.st === 'waiting'; });
      if (!nx) break;
      active++;
      nx.st = 'uploading';
      renderUpRow(nx);
      uploadOne(nx);
    }
  }
  function wait(ms) { return new Promise(function (r) { window.setTimeout(r, ms); }); }

  async function uploadOne(it) {
    var backoff = [1000, 2000, 4000, 8000, 30000];
    try {
      if (it.id) {
        var hr = await fetch('/_ps/upload/' + encodeURIComponent(it.id), { method: 'HEAD' });
        if (hr.ok) it.off = parseInt(hr.headers.get('Upload-Offset') || '0', 10) || 0;
        else { it.id = null; it.off = 0; }
      }
      if (!it.id) {
        var ir = await fetch('/_ps/upload', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json', 'X-PS-CSRF': csrf },
          body: JSON.stringify({ path: curPath, relativeDir: it.rel, name: it.file.name, size: it.file.size, mtime: it.file.lastModified || Date.now() })
        });
        if (!ir.ok) throw new Error('init');
        var idata = await ir.json();
        it.id = idata.id; it.off = idata.offset || 0; it.chunk = idata.chunk || CHUNK;
        if (idata.done) { it.finalName = idata.name; it.st = 'done'; renderUpRow(it); return; }
        saveResume(it);
      }
      while (it.off < it.file.size) {
        if (cancelled) { it.st = 'cancelled'; renderUpRow(it); return; }
        var end = Math.min(it.file.size, it.off + it.chunk);
        try {
          var pr = await fetch('/_ps/upload/' + encodeURIComponent(it.id), {
            method: 'PATCH',
            headers: { 'Content-Type': 'application/octet-stream', 'Upload-Offset': String(it.off), 'X-PS-CSRF': csrf },
            body: it.file.slice(it.off, end)
          });
          if (pr.status === 409) { it.off = parseInt(pr.headers.get('Upload-Offset') || '0', 10) || 0; renderUpRow(it); continue; }
          if (!pr.ok) throw new Error('patch');
          addSample(end - it.off);
          it.retries = 0;
          if (pr.status === 200) {
            var dj = await pr.json();
            it.off = it.file.size; it.finalName = dj.name; dropResume(it.id); it.st = 'done'; renderUpRow(it); return;
          }
          it.off = parseInt(pr.headers.get('Upload-Offset') || String(end), 10) || end;
          renderUpRow(it);
        } catch (err) {
          if (cancelled) { it.st = 'cancelled'; renderUpRow(it); return; }
          await wait(backoff[Math.min(it.retries++, backoff.length - 1)]);
          try {
            var h = await fetch('/_ps/upload/' + encodeURIComponent(it.id), { method: 'HEAD' });
            if (h.ok) it.off = parseInt(h.headers.get('Upload-Offset') || String(it.off), 10) || it.off;
          } catch (e2) {}
        }
      }
      dropResume(it.id); it.st = 'done'; renderUpRow(it);
    } catch (e) { it.st = 'failed'; renderUpRow(it); }
    finally { active--; pump(); }
  }

  window.addEventListener('beforeunload', function (e) { if (active > 0) { e.preventDefault(); e.returnValue = ''; } });

  async function readDrop(dt) {
    var out = [];
    if (dt.items && dt.items.length) {
      var list = [];
      for (var i = 0; i < dt.items.length; i++) {
        var en = dt.items[i].webkitGetAsEntry ? dt.items[i].webkitGetAsEntry() : null;
        if (en) list.push(en);
        else { var f = dt.items[i].getAsFile(); if (f) out.push({ file: f, relativeDir: '' }); }
      }
      for (var j = 0; j < list.length; j++) await walk(list[j], '', out);
      return out;
    }
    if (dt.files) for (var k = 0; k < dt.files.length; k++) out.push({ file: dt.files[k], relativeDir: '' });
    return out;
  }
  function walk(en, pre, out) {
    return new Promise(function (res) {
      if (en.isFile) en.file(function (f) { out.push({ file: f, relativeDir: pre }); res(); }, res);
      else if (en.isDirectory) {
        var rd = en.createReader(), sub = pre ? pre + '/' + en.name : en.name, all = [];
        (function more() {
          rd.readEntries(async function (b) {
            if (!b.length) { for (var i = 0; i < all.length; i++) await walk(all[i], sub, out); res(); }
            else { all = all.concat(Array.from(b)); more(); }
          }, res);
        })();
      } else res();
    });
  }

  if (page === 'dropbox') {
    var z = $('ps-drop-zone'), ch = $('ps-choose-files'), fi = $('ps-file-input'), di = $('ps-dir-input');
    if (ch && fi) ch.addEventListener('click', function (e) { e.stopPropagation(); (e.altKey && di ? di : fi).click(); });
    if (z && fi) {
      z.addEventListener('click', function () { fi.click(); });
      z.addEventListener('dragover', function (e) { e.preventDefault(); z.classList.add('is-over'); });
      z.addEventListener('dragleave', function () { z.classList.remove('is-over'); });
      z.addEventListener('drop', async function (e) { e.preventDefault(); z.classList.remove('is-over'); enqueue(await readDrop(e.dataTransfer)); });
    }
    if (fi) fi.addEventListener('change', function () { enqueue(Array.from(fi.files)); fi.value = ''; });
    if (di) di.addEventListener('change', function () { enqueue(Array.from(di.files)); di.value = ''; });
    return;
  }
  if (page !== 'folder') return;

  var vKey = 'ps_view_' + shareId, curView = localStorage.getItem(vKey) || ds.defaultView || 'list';
  var curSort = ds.sort || 'new', sorts = ['new', 'old', 'name', 'size'];
  var sLabels = { 'new': 'Newest first', old: 'Oldest first', name: 'Name', size: 'Size' };
  var items = [], sel = new Set(), lastIdx = -1, vItems = [], vIdx = 0;

  var initRows = document.querySelectorAll('#ps-tbody tr[data-path]');
  for (var r = 0; r < initRows.length; r++) {
    var d = initRows[r].dataset;
    items.push({ path: d.path, name: d.name, type: d.type, size: +d.size || 0, mime: d.mime || '', mtime: +d.mtime || 0, href: d.href });
  }

  function setView(v) {
    curView = v; try { localStorage.setItem(vKey, v); } catch (e) {}
    if ($('ps-view-list')) $('ps-view-list').setAttribute('aria-pressed', String(v === 'list'));
    if ($('ps-view-grid')) $('ps-view-grid').setAttribute('aria-pressed', String(v === 'grid'));
    if ($('ps-table')) $('ps-table').hidden = v !== 'list';
    if ($('ps-grid')) { $('ps-grid').hidden = v !== 'grid'; if (v === 'grid') renderGrid(); }
  }
  function isMedia(it) { return it.type !== 'dir' && (it.mime.indexOf('image/') === 0 || it.mime.indexOf('video/') === 0) && it.mime.indexOf('svg') < 0; }
  function isViewable(it) { return isMedia(it) || (it.type !== 'dir' && it.mime.indexOf('audio/') === 0); }

  function renderTable() {
    var tb = $('ps-tbody'); if (!tb) return;
    if (!items.length) { tb.innerHTML = '<tr><td colspan="5" class="ps-empty">This folder is empty.</td></tr>'; return; }
    tb.innerHTML = items.map(function (it, i) {
      var dir = it.type === 'dir', checked = sel.has(it.path), href = it.href || (encodeURI(it.path) + (dir ? '/' : ''));
      var th = isMedia(it)
        ? '<span class="ps-thumb"><img src="/_ps/thumb?path=' + encodeURIComponent(it.path) + '&s=128" alt="" loading="lazy" width="32" height="32"></span>'
        : '<span class="ps-thumb" aria-hidden="true"><svg width="16" height="16"><use href="' + staticBase + '/icons.svg#' + (dir ? 'folder' : 'file') + '"></use></svg></span>';
      var sz = dir ? (it.items != null ? it.items + ' items' : '') : human(it.size);
      var knd = dir ? 'Folder' : (isMedia(it) ? (it.mime.indexOf('video/') === 0 ? 'Video' : 'Photo') : 'File');
      return '<tr data-idx="' + i + '" data-path="' + esc(it.path) + '" class="' + (checked ? 'is-selected' : '') + '">' +
        '<td class="ps-check"><input type="checkbox" class="ps-cb" ' + (checked ? 'checked' : '') + ' aria-label="Select ' + esc(it.name) + '"></td>' +
        '<td class="ps-name"><a class="ps-row-link" href="' + esc(href) + '">' + th + '<span class="ps-name-text"><span class="ps-name-main">' + esc(it.name) + '</span><span class="ps-name-sub">' + esc(sz) + '</span></span></a></td>' +
        '<td class="ps-kind">' + knd + '</td><td class="ps-size">' + esc(sz) + '</td><td class="ps-mod">' + esc(fmtDate(it.mtime)) + '</td></tr>';
    }).join('');
  }

  function renderGrid() {
    var g = $('ps-grid'); if (!g) return;
    g.innerHTML = items.map(function (it, i) {
      var dir = it.type === 'dir', checked = sel.has(it.path);
      var media = isMedia(it)
        ? '<img src="/_ps/thumb?path=' + encodeURIComponent(it.path) + '&s=512" alt="' + esc(it.name) + '" loading="lazy">'
        : '<div class="ps-tile-fallback"><svg width="24" height="24"><use href="' + staticBase + '/icons.svg#' + (dir ? 'folder' : 'file') + '"></use></svg><span>' + esc(it.name) + '</span></div>';
      var dur = it.durationMs ? '<span class="ps-tile-dur"><svg width="12" height="12"><use href="' + staticBase + '/icons.svg#video"></use></svg>' + esc(fmtDur(it.durationMs)) + '</span>' : '';
      return '<div class="ps-tile ' + (checked ? 'is-selected' : '') + '" data-idx="' + i + '" data-path="' + esc(it.path) + '">' + media + dur +
        '<div class="ps-tile-shade">' + esc(it.name) + '</div><input type="checkbox" class="ps-cb ps-tile-cb" ' + (checked ? 'checked' : '') + ' aria-label="Select ' + esc(it.name) + '"></div>';
    }).join('');
  }

  function updateSelBar() {
    var n = sel.size;
    if ($('ps-toolbar-default')) $('ps-toolbar-default').hidden = n > 0;
    if ($('ps-toolbar-selection')) $('ps-toolbar-selection').hidden = n === 0;
    if ($('ps-sel-delete')) $('ps-sel-delete').hidden = !canModify || n === 0;
    if ($('ps-sel-summary') && n > 0) {
      var bytes = items.reduce(function (a, it) { return a + (sel.has(it.path) ? (it.size || 0) : 0); }, 0);
      $('ps-sel-summary').textContent = n + ' selected, ' + human(bytes);
    }
  }
  function toggleSel(idx, shift) {
    var it = items[idx]; if (!it) return;
    if (shift && lastIdx >= 0) { for (var i = Math.min(lastIdx, idx); i <= Math.max(lastIdx, idx); i++) sel.add(items[i].path); }
    else if (sel.has(it.path)) sel.delete(it.path); else sel.add(it.path);
    lastIdx = idx;
    if (curView === 'grid') renderGrid(); else renderTable();
    updateSelBar();
  }

  function openViewer(it) {
    vItems = items.filter(isViewable);
    vIdx = vItems.findIndex(function (x) { return x.path === it.path; });
    if (vIdx < 0) return false;
    $('ps-viewer').hidden = false;
    if ($('ps-viewer-hint')) $('ps-viewer-hint').hidden = localStorage.getItem('ps_viewer_hint_seen') === '1';
    drawViewer();
    return true;
  }
  function drawViewer() {
    var it = vItems[vIdx]; if (!it) return;
    $('ps-viewer-name').textContent = it.name;
    $('ps-viewer-meta').textContent = human(it.size) + (it.mtime ? ', ' + fmtDate(it.mtime) : '');
    $('ps-viewer-count').textContent = (vIdx + 1) + ' of ' + vItems.length;
    var url = it.href || encodeURI(it.path);
    $('ps-viewer-dl').href = url + (url.indexOf('?') >= 0 ? '&' : '?') + 'dl=1';
    $('ps-viewer-media').innerHTML = it.mime.indexOf('video/') === 0
      ? '<video controls preload="metadata" src="' + esc(url) + '"></video>'
      : (it.mime.indexOf('audio/') === 0 ? '<audio controls src="' + esc(url) + '"></audio>' : '<img src="' + esc(url) + '" alt="' + esc(it.name) + '">');
  }
  function stepViewer(d) {
    if (!vItems.length) return;
    try { localStorage.setItem('ps_viewer_hint_seen', '1'); } catch (e) {}
    if ($('ps-viewer-hint')) $('ps-viewer-hint').hidden = true;
    vIdx = (vIdx + d + vItems.length) % vItems.length;
    drawViewer();
  }
  function closeViewer() { $('ps-viewer').hidden = true; $('ps-viewer-media').innerHTML = ''; }

  async function refreshList(reset) {
    try {
      var r = await fetch('/_ps/api/list?path=' + encodeURIComponent(curPath) + '&sort=' + encodeURIComponent(curSort) + '&offset=0&limit=500');
      if (!r.ok) return;
      var data = await r.json();
      items = (data.items || []).map(function (it) { it.href = encodeURI(it.path) + (it.type === 'dir' ? '/' : ''); return it; });
      if (reset) sel.clear();
      renderTable(); if (curView === 'grid') renderGrid(); updateSelBar();
      var bytes = items.reduce(function (a, b) { return a + (b.size || 0); }, 0);
      if ($('ps-summary')) $('ps-summary').textContent = items.length + (items.length === 1 ? ' item, ' : ' items, ') + human(bytes);
      if ($('ps-showing')) $('ps-showing').textContent = 'Showing ' + items.length + ' of ' + (data.total || items.length) + ' items, ' + human(bytes);
    } catch (e) {}
  }

  setView(curView);
  if ($('ps-view-list')) $('ps-view-list').addEventListener('click', function () { setView('list'); });
  if ($('ps-view-grid')) $('ps-view-grid').addEventListener('click', function () { setView('grid'); });
  if ($('ps-sort-btn')) $('ps-sort-btn').addEventListener('click', function () { curSort = sorts[(sorts.indexOf(curSort) + 1) % 4]; $('ps-sort-btn').textContent = sLabels[curSort]; refreshList(false); });
  if ($('ps-select-all')) $('ps-select-all').addEventListener('change', function (e) { if (e.target.checked) items.forEach(function (it) { sel.add(it.path); }); else sel.clear(); renderTable(); updateSelBar(); });
  if ($('ps-tbody')) $('ps-tbody').addEventListener('click', function (e) {
    var tr = e.target.closest('tr[data-path]'); if (!tr) return;
    var idx = items.findIndex(function (x) { return x.path === tr.dataset.path; });
    if (e.target.classList.contains('ps-cb')) { toggleSel(idx, e.shiftKey); return; }
    if (items[idx] && isViewable(items[idx])) { e.preventDefault(); openViewer(items[idx]); }
  });
  if ($('ps-grid')) $('ps-grid').addEventListener('click', function (e) {
    var tile = e.target.closest('.ps-tile'); if (!tile) return;
    var idx = +tile.dataset.idx;
    if (e.target.classList.contains('ps-cb')) { e.stopPropagation(); toggleSel(idx, e.shiftKey); return; }
    var it = items[idx]; if (!it) return;
    if (it.type === 'dir' || !openViewer(it)) window.location.href = it.href;
  });
  if ($('ps-sel-clear')) $('ps-sel-clear').addEventListener('click', function () { sel.clear(); if (curView === 'grid') renderGrid(); else renderTable(); updateSelBar(); });
  if ($('ps-sel-zip')) $('ps-sel-zip').addEventListener('click', function () {
    var p = new URLSearchParams(); sel.forEach(function (x) { p.append('paths', x); });
    fetch('/_ps/zip', { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded', 'X-PS-CSRF': csrf }, body: p.toString() })
      .then(function (r) { return r.blob(); }).then(function (b) {
        var u = URL.createObjectURL(b), a = document.createElement('a');
        a.href = u; a.download = (ds.shareName || 'share') + ' selection.zip'; a.click();
        window.setTimeout(function () { URL.revokeObjectURL(u); }, 10000);
      });
  });
  if ($('ps-sel-delete')) $('ps-sel-delete').addEventListener('click', async function () {
    var n = sel.size;
    if (!window.confirm('Delete ' + n + (n === 1 ? ' file' : ' files') + ' from ' + owner + "'s phone? This can't be undone.")) return;
    var r = await fetch('/_ps/api/delete', { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-PS-CSRF': csrf }, body: JSON.stringify({ paths: Array.from(sel) }) });
    if (r.ok) refreshList(true);
  });

  var sTimer = null;
  if ($('ps-search')) $('ps-search').addEventListener('input', function (e) {
    window.clearTimeout(sTimer);
    var q = e.target.value.trim();
    sTimer = window.setTimeout(async function () {
      if (!q) { refreshList(false); return; }
      var r = await fetch('/_ps/api/search?q=' + encodeURIComponent(q) + '&path=' + encodeURIComponent(curPath));
      if (!r.ok) return;
      var data = await r.json();
      items = (data.items || []).map(function (it) { it.href = encodeURI(it.path) + (it.type === 'dir' ? '/' : ''); return it; });
      renderTable(); if (curView === 'grid') renderGrid();
    }, 220);
  });
  if ($('ps-search-toggle')) $('ps-search-toggle').addEventListener('click', function () { $('ps-search-wrap').classList.toggle('is-open'); if ($('ps-search')) $('ps-search').focus(); });
  if ($('ps-viewer-close')) $('ps-viewer-close').addEventListener('click', closeViewer);
  if ($('ps-viewer-prev')) $('ps-viewer-prev').addEventListener('click', function () { stepViewer(-1); });
  if ($('ps-viewer-next')) $('ps-viewer-next').addEventListener('click', function () { stepViewer(1); });
  document.addEventListener('keydown', function (e) {
    if ($('ps-viewer').hidden) return;
    if (e.key === 'Escape') closeViewer();
    else if (e.key === 'ArrowLeft') stepViewer(-1);
    else if (e.key === 'ArrowRight') stepViewer(1);
    else if (e.key === 'd' || e.key === 'D') $('ps-viewer-dl').click();
  });

  if (canUpload) {
    var upBtn = $('ps-upload-btn'), fi2 = $('ps-file-input'), di2 = $('ps-dir-input');
    if (upBtn && fi2) upBtn.addEventListener('click', function (e) { (e.altKey && di2 ? di2 : fi2).click(); });
    if (fi2) fi2.addEventListener('change', function () { enqueue(Array.from(fi2.files)); fi2.value = ''; });
    if (di2) di2.addEventListener('change', function () { enqueue(Array.from(di2.files)); di2.value = ''; });
    var depth = 0, ov = $('ps-drop-overlay');
    window.addEventListener('dragenter', function (e) { if (e.dataTransfer && e.dataTransfer.types && e.dataTransfer.types.indexOf('Files') >= 0) { depth++; if (ov) ov.hidden = false; } });
    window.addEventListener('dragover', function (e) { e.preventDefault(); });
    window.addEventListener('dragleave', function () { depth = Math.max(0, depth - 1); if (depth === 0 && ov) ov.hidden = true; });
    window.addEventListener('drop', async function (e) { e.preventDefault(); depth = 0; if (ov) ov.hidden = true; enqueue(await readDrop(e.dataTransfer)); });
    if ($('ps-up-toggle')) $('ps-up-toggle').addEventListener('click', function () { collapsed = !collapsed; $('ps-up-list').hidden = collapsed; $('ps-up-foot').hidden = collapsed; $('ps-up-toggle').textContent = collapsed ? 'Show' : 'Hide'; });
    if ($('ps-up-cancel')) $('ps-up-cancel').addEventListener('click', function () { cancelled = true; queue.forEach(function (x) { if (x.st === 'waiting') { x.st = 'cancelled'; renderUpRow(x); } }); });
    var pend = getResumes();
    if (pend.length > 0 && $('ps-upload-panel')) {
      $('ps-upload-panel').hidden = false;
      $('ps-up-title').textContent = 'Resume ' + pend.length + (pend.length === 1 ? ' unfinished upload' : ' unfinished uploads');
      $('ps-up-sub').textContent = 'Choose the same file again to pick up where it stopped.';
      $('ps-up-foot').innerHTML = '<button type="button" class="ps-btn ps-btn-primary" id="ps-up-rpick">Choose file</button><button type="button" class="ps-btn ps-btn-quiet" id="ps-up-rdism">Dismiss</button>';
      $('ps-up-rpick').addEventListener('click', function () { if (fi2) fi2.click(); });
      $('ps-up-rdism').addEventListener('click', function () { setResumes([]); $('ps-upload-panel').hidden = true; });
    }
  }
})();
