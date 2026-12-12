(function () {
  // Only run inside the Capacitor Android/iOS app
  if (!window.Capacitor || !window.Capacitor.isNativePlatform()) return;

  const origClick = HTMLAnchorElement.prototype.click;

  HTMLAnchorElement.prototype.click = async function () {
    const href = this.getAttribute('href') || '';
    const downloadName = this.getAttribute('download') || 'output.pdf';

    // Intercept blob: and data: downloads created by PDF tools
    if (this.hasAttribute('download') && (href.startsWith('blob:') || href.startsWith('data:'))) {
      try {
        const res = await fetch(href);
        const blob = await res.blob();
        const base64Data = await new Promise((resolve, reject) => {
          const reader = new FileReader();
          reader.onloadend = () => resolve(reader.result.split(',')[1]);
          reader.onerror = reject;
          reader.readAsDataURL(blob);
        });

        const { Filesystem, Share } = window.Capacitor.Plugins;
        const saved = await Filesystem.writeFile({
          path: downloadName,
          data: base64Data,
          directory: 'CACHE'
        });

        await Share.share({
          title: downloadName,
          url: saved.uri,
          dialogTitle: 'Save or share PDF'
        });
        return;
      } catch (err) {
        alert('Save failed: ' + (err.message || err));
        return;
      }
    }

    return origClick.call(this);
  };
})();
