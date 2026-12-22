/**
 * Browser entry for @dsh-external/dsh-advisor-mobile-patch.
 * Pure DOM/CSS: no React internals, network, storage, credentials or build step.
 */
window.__ModuleLoader__.load({
  id: "@dsh-external/dsh-advisor-mobile-patch",
  factory: (require) => {
    var module = { exports: {} };
    var exports = module.exports;
    Object.defineProperty(exports, Symbol.toStringTag, { value: "Module" });

    const STYLE_ID = "dsh-advisor-mobile-patch";
    const CSS = `/*
 * @dsh-external/dsh-advisor-mobile-patch 0.1.0
 * Target: dsh-advisor 1.2.0 (b517dda3c393bbec93aef8780c53d8298124f0d4).
 * Every rule is scoped to an Advisor root and only exists below 621 CSS px.
 */
@media (max-width: 620px) {
  /* Upstream wraps only .dsh-ma-setting-mode. Other rows then give a 100%-wide
     control the same line as a min-width:0 copy column, collapsing the copy to 0px. */
  .dsh-ma-root .dsh-ma-row {
    flex-wrap: wrap !important;
    align-items: flex-start !important;
    gap: 8px 12px !important;
    padding-left: 6px !important;
    padding-right: 6px !important;
  }
  .dsh-ma-root .dsh-ma-row > .dsh-ma-row-copy {
    flex: 1 1 200px !important;
    min-width: 0 !important;
  }
  /* An explicit auto width avoids the 6px right overflow caused by width:100%
     plus the row's horizontal padding. Flex wraps controls onto their own line. */
  .dsh-ma-root .dsh-ma-row > .dsh-ma-mode-control {
    flex: 1 1 100% !important;
    width: auto !important;
    max-width: 100% !important;
    min-width: 0 !important;
    flex-wrap: wrap !important;
  }
  .dsh-ma-root .dsh-ma-row > .dsh-ma-mode-control > .dsh-ma-select-wrap {
    flex: 1 1 100% !important;
    width: 100% !important;
    max-width: 100% !important;
    min-width: 0 !important;
  }
  /* Inline widths 268px/230px otherwise win over upstream's non-important rule. */
  .dsh-ma-root .dsh-ma-row .dsh-ma-select {
    width: 100% !important;
    max-width: 100% !important;
    min-width: 0 !important;
    height: 44px !important;
  }
  .dsh-ma-root .dsh-ma-row > .dsh-ma-steps-control {
    max-width: 100% !important;
    flex-wrap: wrap !important;
  }
  /* Touch ergonomics for controls measured at only 30-32px high on the phone. */
  .dsh-ma-root .dsh-ma-input {
    height: 44px !important;
  }
  .dsh-ma-root .dsh-ma-btn {
    min-height: 44px !important;
    height: auto !important;
    padding-left: 14px !important;
    padding-right: 14px !important;
  }
  .dsh-ma-root .dsh-ma-switch {
    width: 52px !important;
    height: 32px !important;
  }
  .dsh-ma-root .dsh-ma-switch::after {
    left: 4px !important;
    top: 4px !important;
    width: 24px !important;
    height: 24px !important;
  }
  .dsh-ma-root .dsh-ma-switch[aria-checked="true"]::after {
    transform: translateX(20px) !important;
  }
  /* Prompt studio: stack the toolbar cleanly and avoid fixed 230/240px fields. */
  .dsh-ma-root .dsh-ma-prompt-toolbar > .dsh-ma-select-wrap {
    flex: 1 1 100% !important;
    width: 100% !important;
    max-width: 100% !important;
    min-width: 0 !important;
  }
  .dsh-ma-root .dsh-ma-prompt-toolbar .dsh-ma-select {
    width: 100% !important;
    max-width: 100% !important;
    min-width: 0 !important;
    height: 44px !important;
  }
  .dsh-ma-root .dsh-ma-prompt-name {
    flex: 1 1 100% !important;
    width: 100% !important;
    max-width: 100% !important;
    min-width: 0 !important;
    height: 44px !important;
  }
}`;

    function install(doc) {
      if (!doc || typeof doc.createElement !== "function") return function () {};
      const parent = doc.head || doc.documentElement;
      if (!parent || typeof parent.appendChild !== "function") return function () {};
      // A reloaded module owns its own element; the old disposer cannot remove it.
      const previous = typeof doc.getElementById === "function" ? doc.getElementById(STYLE_ID) : null;
      if (previous && previous.parentNode) previous.parentNode.removeChild(previous);
      const style = doc.createElement("style");
      style.id = STYLE_ID;
      style.setAttribute("data-dsh-advisor-mobile-patch", "0.1.0");
      style.textContent = CSS;
      parent.appendChild(style);
      return function () {
        if (style.parentNode) style.parentNode.removeChild(style);
      };
    }

    function apply(ctx) {
      if (typeof document === "undefined" || !document) return;
      if (ctx && typeof ctx.effect === "function") {
        ctx.effect(() => install(document), "dsh-advisor-mobile-patch: scoped mobile styles");
      } else {
        install(document);
      }
    }

    exports.STYLE_ID = STYLE_ID;
    exports.ADVISOR_MOBILE_CSS = CSS;
    exports.name = "dsh-advisor-mobile-patch-client";
    exports.inject = [];
    exports.apply = apply;
    return module.exports;
  }
});
