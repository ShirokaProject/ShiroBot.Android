package org.shiroka.bot

internal object WebBridge {
    fun themeObserverScript(): String = """
        (function(){
          try {
            function reportTheme() {
              var root = document.documentElement;
              var color = root.getAttribute('data-color') || 'paper';
              var mode = root.getAttribute('data-mode') || 'auto';
              if (window.ShiroThemeBridge && window.ShiroThemeBridge.onThemeChanged) {
                window.ShiroThemeBridge.onThemeChanged(color, mode);
              }
            }
            reportTheme();
            if (!window.__shirobotThemeObserver) {
              window.__shirobotThemeObserver = new MutationObserver(reportTheme);
              window.__shirobotThemeObserver.observe(document.documentElement, {
                attributes: true,
                attributeFilter: ['data-color', 'data-mode']
              });
            }
          } catch (e) {}
        })();
    """.trimIndent()
}
