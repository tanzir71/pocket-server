(function () {
  function fmtSize(bytes) {
    if (!bytes || bytes <= 0) return '';
    return (bytes / 1048576).toFixed(1).replace(/\.0$/, '') + ' MB';
  }

  fetch('release.json', { cache: 'no-cache' })
    .then(function (r) { return r.ok ? r.json() : null; })
    .then(function (data) {
      if (!data) return;
      var assets = Array.isArray(data.assets) ? data.assets : [];
      var primary = null;
      for (var i = 0; i < assets.length; i++) {
        if (assets[i].abi === data.primary) { primary = assets[i]; break; }
      }
      if (!primary && assets.length) primary = assets[0];

      var version = data.version || '';
      var size = fmtSize(primary ? primary.sizeBytes : data.sizeBytes);
      var sha = (primary && primary.sha256) || data.sha256 || '';
      var url = (primary && primary.url) || data.releasesUrl || '';
      var releasesUrl = data.releasesUrl || 'https://github.com/tanzir71/pocket-server/releases';

      document.querySelectorAll('[data-release="version"]').forEach(function (el) {
        if (version) el.textContent = version;
      });
      document.querySelectorAll('[data-release="size"]').forEach(function (el) {
        if (size) el.textContent = size;
      });
      document.querySelectorAll('[data-release="sha"]').forEach(function (el) {
        if (sha) el.textContent = sha;
      });
      document.querySelectorAll('[data-release="url"]').forEach(function (el) {
        if (url) el.setAttribute('href', url);
      });
      document.querySelectorAll('[data-release="releases"]').forEach(function (el) {
        el.setAttribute('href', releasesUrl);
      });
    })
    .catch(function () {});
})();
