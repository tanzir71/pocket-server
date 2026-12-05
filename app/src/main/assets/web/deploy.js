(function () {
  var dropZone = document.getElementById('dropZone');
  var folderInput = document.getElementById('folderInput');
  var zipInput = document.getElementById('zipInput');
  var uploadStatus = document.getElementById('uploadStatus');
  var pendingCard = document.getElementById('pendingCard');
  var pendingTitle = document.getElementById('pendingTitle');
  var pendingMeta = document.getElementById('pendingMeta');
  var pendingDiffSummary = document.getElementById('pendingDiffSummary');
  var pendingDiffList = document.getElementById('pendingDiffList');
  var pendingVideoWarn = document.getElementById('pendingVideoWarn');
  var pendingPreviewLink = document.getElementById('pendingPreviewLink');
  var publishBtn = document.getElementById('publishBtn');
  var discardBtn = document.getElementById('discardBtn');
  var releasesList = document.getElementById('releasesList');
  var curlSnippet = document.getElementById('curlSnippet');
  var githubLine = document.getElementById('githubLine');
  var parseErrorsCard = document.getElementById('parseErrorsCard');
  var parseErrorsList = document.getElementById('parseErrorsList');

  var currentPending = null;

  function fmtBytes(b) {
    if (b < 1024) return b + ' B';
    if (b < 1048576) return (b / 1024).toFixed(1) + ' KB';
    return (b / 1048576).toFixed(1) + ' MB';
  }

  function loadState() {
    fetch('/_ps/deploy/state', { credentials: 'same-origin' })
      .then(function (r) { return r.json(); })
      .then(renderState)
      .catch(function () { uploadStatus.textContent = 'Could not load deploy state.'; });
  }

  function renderState(s) {
    var origin = window.location.origin;
    curlSnippet.textContent = 'curl -X PUT "' + origin + '/_ps/deploy?publish=1" \\\n  -H "Authorization: Bearer YOUR_TOKEN" \\\n  --data-binary @site.zip';
    githubLine.textContent = s.githubSummary ? ('GitHub source: ' + s.githubSummary) : 'GitHub pull: not configured.';

    if (s.parseErrors && s.parseErrors.length) {
      parseErrorsCard.hidden = false;
      parseErrorsList.textContent = s.parseErrors.join(' | ');
    } else {
      parseErrorsCard.hidden = true;
    }

    if (s.pending) {
      currentPending = s.pending;
      pendingCard.hidden = false;
      pendingTitle.textContent = 'Release ' + s.pending.n;
      pendingMeta.textContent = s.pending.files + ' files, ' + fmtBytes(s.pending.bytes);
      var ch = s.pending.changed || [];
      var ad = s.pending.added || [];
      var rm = s.pending.removed || [];
      pendingDiffSummary.textContent = ch.length + ' changed, ' + ad.length + ' added, ' + rm.length + ' removed';
      pendingDiffList.innerHTML = '';
      ch.forEach(function (p) { addDiffRow(p, 'Changed'); });
      ad.forEach(function (p) { addDiffRow(p, 'Added'); });
      rm.forEach(function (p) { addDiffRow(p, 'Removed'); });
      pendingVideoWarn.hidden = !s.pending.hasLargeVideo;
      pendingPreviewLink.href = s.pending.preview;
      pendingPreviewLink.textContent = origin + s.pending.preview;
      publishBtn.textContent = 'Publish release ' + s.pending.n;
    } else {
      currentPending = null;
      pendingCard.hidden = true;
    }

    releasesList.innerHTML = '';
    var list = s.releases || [];
    if (!list.length) {
      var empty = document.createElement('p');
      empty.className = 'dep-cap';
      empty.textContent = 'No releases yet.';
      releasesList.appendChild(empty);
      return;
    }
    list.forEach(function (r) {
      var row = document.createElement('div');
      row.className = 'dep-row';
      var left = document.createElement('div');
      var title = document.createElement('div');
      title.style.fontWeight = '500';
      title.textContent = 'Release ' + r.n;
      var meta = document.createElement('div');
      meta.className = 'dep-cap';
      meta.textContent = r.files + ' files, ' + fmtBytes(r.bytes) + (r.sourceDetail ? (' (' + r.sourceDetail + ')') : '');
      left.appendChild(title);
      left.appendChild(meta);
      row.appendChild(left);

      if (r.isLive) {
        var tag = document.createElement('span');
        tag.className = 'dep-tag live';
        tag.textContent = 'Live';
        row.appendChild(tag);
      } else if (r.n > s.live) {
        var np = document.createElement('span');
        np.className = 'dep-tag';
        np.textContent = 'Not published';
        row.appendChild(np);
      } else {
        var rb = document.createElement('button');
        rb.type = 'button';
        rb.className = 'dep-btn';
        rb.textContent = 'Roll back';
        rb.onclick = function () { doAction('/_ps/deploy/' + r.n + '/rollback'); };
        row.appendChild(rb);
      }
      releasesList.appendChild(row);
    });
  }

  function addDiffRow(path, label) {
    var d = document.createElement('div');
    d.className = 'dep-diff-item';
    var p = document.createElement('span');
    p.textContent = path;
    var l = document.createElement('span');
    l.style.color = 'var(--muted)';
    l.textContent = label;
    d.appendChild(p);
    d.appendChild(l);
    pendingDiffList.appendChild(d);
  }

  function doAction(url) {
    fetch(url, { method: 'POST', credentials: 'same-origin' })
      .then(function (r) {
        if (!r.ok) throw new Error('Request failed');
        loadState();
      })
      .catch(function () { uploadStatus.textContent = 'Action failed. Try refreshing.'; });
  }

  function uploadZip(file) {
    uploadStatus.textContent = 'Uploading ' + file.name + '…';
    fetch('/_ps/deploy', { method: 'PUT', credentials: 'same-origin', body: file })
      .then(function (r) { return r.json().then(function (d) { return { ok: r.ok, d: d }; }); })
      .then(function (res) {
        if (!res.ok) {
          uploadStatus.textContent = res.d.error || 'Upload failed.';
          return;
        }
        uploadStatus.textContent = 'Release ' + res.d.release + ' ready to preview.';
        loadState();
      })
      .catch(function () { uploadStatus.textContent = 'Upload failed.'; });
  }

  function uploadFolderFiles(files) {
    var arr = Array.prototype.slice.call(files);
    if (!arr.length) return;
    uploadStatus.textContent = 'Starting release (' + arr.length + ' files)…';
    fetch('/_ps/deploy/stage', { method: 'POST', credentials: 'same-origin' })
      .then(function (r) { return r.json(); })
      .then(function (st) {
        var rel = st.release;
        var idx = 0;
        function next() {
          if (idx >= arr.length) {
            return fetch('/_ps/deploy/' + rel + '/finish', { method: 'POST', credentials: 'same-origin' })
              .then(function () {
                uploadStatus.textContent = 'Release ' + rel + ' ready to preview.';
                loadState();
              });
          }
          var f = arr[idx++];
          var relPath = f.webkitRelativePath || f.name;
          var parts = relPath.split('/');
          if (parts.length > 1) parts.shift();
          var clean = '/' + parts.join('/');
          uploadStatus.textContent = 'Uploading ' + idx + ' of ' + arr.length + '…';
          return fetch('/_ps/deploy/' + rel + '/file?path=' + encodeURIComponent(clean), {
            method: 'POST',
            credentials: 'same-origin',
            body: f
          }).then(next);
        }
        return next();
      })
      .catch(function () { uploadStatus.textContent = 'Folder upload failed.'; });
  }

  document.getElementById('pickFolderBtn').onclick = function () { folderInput.click(); };
  document.getElementById('pickZipBtn').onclick = function () { zipInput.click(); };
  folderInput.onchange = function () { uploadFolderFiles(folderInput.files); folderInput.value = ''; };
  zipInput.onchange = function () { if (zipInput.files[0]) uploadZip(zipInput.files[0]); zipInput.value = ''; };

  dropZone.ondragover = function (e) { e.preventDefault(); dropZone.classList.add('drag'); };
  dropZone.ondragleave = function () { dropZone.classList.remove('drag'); };
  dropZone.ondrop = function (e) {
    e.preventDefault();
    dropZone.classList.remove('drag');
    var f = e.dataTransfer.files;
    if (f && f.length === 1 && /\.zip$/i.test(f[0].name)) {
      uploadZip(f[0]);
    } else if (f && f.length) {
      uploadFolderFiles(f);
    }
  };

  publishBtn.onclick = function () { if (currentPending) doAction('/_ps/deploy/' + currentPending.n + '/publish'); };
  discardBtn.onclick = function () { if (currentPending) doAction('/_ps/deploy/' + currentPending.n + '/discard'); };

  loadState();
})();
