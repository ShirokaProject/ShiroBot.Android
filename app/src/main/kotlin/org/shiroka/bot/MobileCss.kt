package org.shiroka.bot

internal object MobileCss {
    val CSS: String = """
        *, *::before, *::after {
          -webkit-tap-highlight-color: transparent !important;
        }
        html, body {
          overscroll-behavior: none !important;
        }
        /* Android APK host owns the local backend token: suppress web remember-key prompt & logout button */
        .remember-prompt,
        .md3-top-app-bar .logout-button {
          display: none !important;
        }

        @media (max-width: 820px) {
          .el-overlay-dialog {
            padding: 12px 0 !important;
            box-sizing: border-box !important;
          }
          .hub-detail-dialog.el-dialog {
            margin: auto !important;
            align-self: center !important;
            width: calc(100vw - 16px) !important;
            max-width: calc(100vw - 16px) !important;
            max-height: calc(100dvh - 24px) !important;
            border-radius: 22px !important;
          }
          .hub-detail-dialog .dialog-shell {
            max-height: calc(100dvh - 24px) !important;
            height: auto !important;
          }
          .hub-detail-dialog .dialog-config-body {
            flex: 1 1 auto !important;
            min-height: 0 !important;
            height: auto !important;
            max-height: none !important;
            overflow: hidden !important;
          }
          .hub-detail-dialog .dialog-single-body {
            flex: 1 1 auto !important;
            min-height: 0 !important;
            height: auto !important;
            overflow-y: auto !important;
            -webkit-overflow-scrolling: touch;
          }
          .hub-detail-dialog .inline-cfg,
          .hub-detail-dialog .inline-cfg.has-sidebar {
            display: flex !important;
            flex-direction: column !important;
            flex: 1 1 auto !important;
            min-height: 0 !important;
            height: auto !important;
            max-height: 100% !important;
            overflow: hidden !important;
          }
          .hub-detail-dialog .inline-cfg-side {
            flex: 0 0 auto !important;
            gap: 8px !important;
            padding: 8px 12px !important;
          }
          .hub-detail-dialog .inline-cfg-side-scroll {
            padding-right: 6px !important;
            scroll-padding-inline: 12px !important;
          }
          .hub-detail-dialog .inline-cfg-main {
            flex: 1 1 auto !important;
            min-height: 0 !important;
            display: flex !important;
            flex-direction: column !important;
            overflow: hidden !important;
          }
          .hub-detail-dialog .inline-cfg-body,
          .hub-detail-dialog .inline-cfg-raw {
            flex: 1 1 auto !important;
            min-height: 0 !important;
            overflow-y: auto !important;
            -webkit-overflow-scrolling: touch;
            padding: 14px 12px !important;
          }
          .hub-detail-dialog .inline-cfg-foot {
            flex: 0 0 auto !important;
            padding: 10px 12px !important;
          }
        }

        @media (max-width: 680px) {
          .hub-detail-dialog .dialog-header {
            flex-wrap: wrap !important;
            align-items: center !important;
            gap: 8px 10px !important;
            padding: 12px 14px !important;
          }
          .hub-detail-dialog .dialog-head-info {
            flex: 1 1 170px !important;
            gap: 10px !important;
          }
          .hub-detail-dialog .dialog-head-actions {
            margin-left: auto !important;
            gap: 6px !important;
          }
          .hub-detail-dialog .dialog-head-actions .el-switch__core {
            min-width: 44px !important;
            height: 26px !important;
          }
          .hub-detail-dialog .dialog-head-actions .el-switch__core .el-switch__action {
            width: 14px !important;
            height: 14px !important;
            left: 4px !important;
          }
          .hub-detail-dialog .dialog-head-actions .el-switch.is-checked .el-switch__core .el-switch__action {
            width: 20px !important;
            height: 20px !important;
            left: calc(100% - 22px) !important;
          }
          .hub-detail-dialog .drawer-close-btn {
            width: 30px !important;
            height: 30px !important;
          }

          .el-dialog:not(.hub-detail-dialog) {
            width: min(560px, calc(100vw - 24px)) !important;
            max-width: calc(100vw - 24px) !important;
            margin: auto !important;
            align-self: center !important;
          }
          .plugin-upload-overlay .el-overlay-dialog {
            padding: 12px !important;
          }
          .plugin-upload-dialog .el-dialog__header {
            padding: 16px 16px 0 !important;
          }
          .plugin-upload-dialog .el-dialog__body {
            padding: 12px 16px 16px !important;
          }
          .plugin-upload-dialog .el-dialog__footer {
            padding: 0 16px 16px !important;
          }
          .el-message-box {
            width: calc(100vw - 28px) !important;
            max-width: calc(100vw - 28px) !important;
            padding: 18px !important;
          }
          .el-popper.log-time-popper,
          .el-select__popper.el-popper {
            max-width: calc(100vw - 16px) !important;
          }
          .field .select-input,
          .field .number-input {
            width: 100% !important;
            max-width: 100% !important;
          }
          .about-page .hero,
          .about-page .versions,
          .about-page .links,
          .about-page .credits {
            padding: 16px !important;
          }
          .about-page .facts > div {
            grid-template-columns: 88px minmax(0, 1fr) !important;
            gap: 10px !important;
          }
          .market-card {
            padding: 14px !important;
          }
          .hub-panel {
            padding: 12px !important;
          }
        }

        @media (max-width: 599px) {
          .md3-app-shell {
            --app-top-bar-height: 56px !important;
          }
          .md3-top-app-bar {
            min-height: 56px !important;
            padding: 8px 14px !important;
          }
          .md3-content-area {
            padding: 10px 12px 16px !important;
          }
          .md3-bottom-bar {
            z-index: 50 !important;
            position: fixed !important;
            inset: auto var(--md-space-3) calc(var(--md-space-3) + env(safe-area-inset-bottom, 0px)) var(--md-space-3) !important;
            height: 62px !important;
            padding: 0 var(--md-space-1) !important;
            border: 1px solid var(--app-floating-bar-border) !important;
            border-radius: var(--md-sys-shape-corner-full) !important;
            background: var(--app-floating-bar-bg) !important;
            -webkit-backdrop-filter: var(--app-frosted-blur) !important;
            backdrop-filter: var(--app-frosted-blur) !important;
            box-shadow: var(--app-floating-bar-shadow) !important;
          }
          .md3-main-area {
            padding-bottom: calc(86px + env(safe-area-inset-bottom, 0px)) !important;
          }
          .logs-page {
            gap: 8px !important;
            min-height: 0 !important;
          }
          .logs-page .stream {
            height: calc(100dvh - 142px) !important;
            min-height: 360px !important;
          }
          .logs-page .console-lines {
            overflow-y: auto !important;
            overflow-x: hidden !important;
            -webkit-overflow-scrolling: touch !important;
            touch-action: pan-y !important;
            overscroll-behavior: auto !important;
          }
          .logs-page .console-lines.nowrap {
            overflow-x: auto !important;
            touch-action: pan-x pan-y !important;
          }
          .logs-page .console-lines.large .log-line {
            content-visibility: visible !important;
            contain-intrinsic-size: none !important;
          }
        }
    """.trimIndent()

    fun injectScript(): String {
        val escaped = CSS
            .replace("\\", "\\\\")
            .replace("`", "\\`")
            .replace("\$", "\\\$")
        return """
            (function(){
              try {
                sessionStorage.removeItem('shirobot.dashboard.offer-remember');
                if (!window.__shirobotAndroidPatched) {
                  window.__shirobotAndroidPatched = true;
                  var origSet = Storage.prototype.setItem;
                  Storage.prototype.setItem = function(k, v) {
                    if (this === window.sessionStorage && k === 'shirobot.dashboard.offer-remember') return;
                    return origSet.apply(this, arguments);
                  };
                }
              } catch (e) {}
              var id = 'shirobot-android-mobile-css';
              var el = document.getElementById(id);
              if (!el) {
                el = document.createElement('style');
                el.id = id;
                (document.head || document.documentElement).appendChild(el);
              }
              el.textContent = `$escaped`;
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
}
