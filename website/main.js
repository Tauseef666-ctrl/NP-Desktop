(() => {
  "use strict";

  const doc = document;
  const root = doc.documentElement;
  const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
  const finePointer = window.matchMedia("(hover: hover) and (pointer: fine)");

  const RELEASE = {
    version: "0.26.0",
    base: "https://github.com/Tauseef666-ctrl/NP-Desktop/releases/download/v0.26.0/",
    files: {
      windows: "NP-Desktop-0.26.0.msi",
      debian: "np-desktop_0.26.0_amd64.deb",
      portable: "np-desktop-0.26.0-linux-x64.tar.gz",
      flatpak: "np-desktop-0.26.0-x86_64.flatpak",
      android: "NewPipe_v0.26.0.apk",
    },
  };

  const PLATFORMS = {
    windows: {
      title: "Windows 10 / 11",
      detail: "64-bit MSI installer. Java and VLC are included.",
      label: "Download .msi",
      meta: "222 MB · x64",
      file: RELEASE.files.windows,
      icon: '<path d="M3 5.5 11 4v7H3V5.5Zm10-1.7 8 1.2V11h-8V3.8ZM3 13h8v7L3 18.5V13Zm10 0h8v6.8l-8 1.2V13Z"/>',
    },
    debian: {
      title: "Debian and Ubuntu",
      detail: "64-bit DEB package. Installs like any system package.",
      label: "Download .deb",
      meta: "191 MB · amd64",
      file: RELEASE.files.debian,
      icon: '<path d="M12 2.5c-3.2 0-5.5 2.6-5.5 6.3 0 2.3 1.1 3.8 1.1 6.2 0 1.5-.6 2.2-1.3 3.4-.4.7.1 1.4.8 1.2 1.7-.5 3-1.5 4.9-1.5s3.2 1 4.9 1.5c.7.2 1.2-.5.8-1.2-.7-1.2-1.3-1.9-1.3-3.4 0-2.4 1.1-3.9 1.1-6.2 0-3.7-2.3-6.3-5.5-6.3Z"/><path d="M9.8 8.2h.01M14.2 8.2h.01"/>',
    },
    android: {
      title: "Android and Android TV",
      detail: "One APK for phones, tablets and TV boxes. D-pad built in.",
      label: "Download .apk",
      meta: "17 MB · universal",
      file: RELEASE.files.android,
      icon: '<path d="m7 9 1.2-2.4M17 9l-1.2-2.4"/><path d="M5 10.5c0-1 .8-1.8 1.8-1.8h10.4c1 0 1.8.8 1.8 1.8v5.2c0 1-.8 1.8-1.8 1.8H6.8c-1 0-1.8-.8-1.8-1.8v-5.2Z"/><path d="M8 17.5V21M16 17.5V21M9 6.5a3 3 0 0 1 6 0"/>',
    },
  };

  const detectPlatform = () => {
    const ua = (navigator.userAgentData && navigator.userAgentData.platform) || navigator.platform || "";
    const agent = `${ua} ${navigator.userAgent}`;
    if (/android/i.test(agent)) return "android";
    if (/linux|x11/i.test(agent)) return "debian";
    return "windows";
  };

  const applyPlatform = (key) => {
    const platform = PLATFORMS[key];
    if (!platform) return;
    const url = RELEASE.base + platform.file;

    doc.querySelectorAll("[data-download-primary]").forEach((link) => {
      link.href = url;
    });

    doc.querySelectorAll("[data-download-label]").forEach((label) => {
      label.textContent = key === "android" ? "Download for Android" : key === "debian" ? "Download for Linux" : "Download for Windows";
    });

    doc.querySelectorAll("[data-download-meta]").forEach((meta) => {
      meta.textContent = key === "android" ? "APK · 17 MB" : key === "debian" ? "DEB package · 191 MB" : "MSI installer · 222 MB";
    });

    const title = doc.getElementById("recommended-title");
    const detail = doc.getElementById("recommended-detail");
    const label = doc.getElementById("recommended-label");
    const meta = doc.getElementById("recommended-meta");
    const icon = doc.getElementById("recommended-icon");
    const download = doc.getElementById("recommended-download");

    if (title) title.textContent = platform.title;
    if (detail) detail.textContent = platform.detail;
    if (label) label.textContent = platform.label;
    if (meta) meta.textContent = platform.meta;
    if (icon) icon.innerHTML = `<svg viewBox="0 0 24 24" aria-hidden="true">${platform.icon}</svg>`;
    if (download) download.href = url;
  };

  const initHeader = () => {
    const header = doc.querySelector(".site-header");
    const progress = doc.getElementById("scroll-progress");
    if (!header) return;

    let ticking = false;

    const update = () => {
      ticking = false;
      const scrollable = doc.documentElement.scrollHeight - window.innerHeight;
      const y = window.scrollY;
      header.classList.toggle("is-scrolled", y > 24);
      if (progress) {
        const ratio = scrollable > 0 ? Math.min(y / scrollable, 1) : 0;
        progress.style.width = `${ratio * 100}%`;
      }
    };

    const onScroll = () => {
      if (ticking) return;
      ticking = true;
      window.requestAnimationFrame(update);
    };

    window.addEventListener("scroll", onScroll, { passive: true });
    window.addEventListener("resize", onScroll, { passive: true });
    update();
  };

  const initMenu = () => {
    const toggle = doc.getElementById("menu-toggle");
    const nav = doc.getElementById("site-nav");
    if (!toggle || !nav) return;

    const setOpen = (open) => {
      toggle.setAttribute("aria-expanded", String(open));
      toggle.setAttribute("aria-label", open ? "Close menu" : "Open menu");
      nav.classList.toggle("is-open", open);
      doc.body.classList.toggle("menu-open", open);
    };

    toggle.addEventListener("click", () => {
      setOpen(toggle.getAttribute("aria-expanded") !== "true");
    });

    nav.addEventListener("click", (event) => {
      if (event.target.closest("a")) setOpen(false);
    });

    doc.addEventListener("click", (event) => {
      if (toggle.getAttribute("aria-expanded") !== "true") return;
      if (event.target.closest("#site-nav") || event.target.closest("#menu-toggle")) return;
      setOpen(false);
    });

    doc.addEventListener("keydown", (event) => {
      if (event.key === "Escape" && toggle.getAttribute("aria-expanded") === "true") {
        setOpen(false);
        toggle.focus();
      }
    });

    window.addEventListener("resize", () => {
      if (window.innerWidth > 960) setOpen(false);
    });
  };

  const initReveal = () => {
    const targets = doc.querySelectorAll("[data-reveal]");
    if (!targets.length) return;

    if (reducedMotion.matches || !("IntersectionObserver" in window)) {
      targets.forEach((node) => node.classList.add("is-visible"));
      return;
    }

    const observer = new IntersectionObserver(
      (entries) => {
        entries.forEach((entry) => {
          if (!entry.isIntersecting) return;
          entry.target.classList.add("is-visible");
          observer.unobserve(entry.target);
        });
      },
      { threshold: 0.12, rootMargin: "0px 0px -6% 0px" }
    );

    targets.forEach((node) => observer.observe(node));
  };

  const initParallax = () => {
    const items = Array.from(doc.querySelectorAll("[data-parallax]"));
    if (!items.length || reducedMotion.matches) return;

    let ticking = false;

    const update = () => {
      ticking = false;
      if (window.innerWidth <= 960) {
        items.forEach((item) => item.style.setProperty("--py", "0px"));
        return;
      }
      const viewport = window.innerHeight;
      items.forEach((item) => {
        const rect = item.getBoundingClientRect();
        const center = rect.top + rect.height / 2;
        const offset = (center - viewport / 2) / viewport;
        const speed = parseFloat(item.dataset.parallax) || 0;
        item.style.setProperty("--py", `${(offset * speed * 140).toFixed(2)}px`);
      });
    };

    const onScroll = () => {
      if (ticking) return;
      ticking = true;
      window.requestAnimationFrame(update);
    };

    window.addEventListener("scroll", onScroll, { passive: true });
    window.addEventListener("resize", onScroll, { passive: true });
    update();
  };

  const initPointerGlow = () => {
    const hero = doc.getElementById("hero");
    const glow = doc.getElementById("pointer-glow");
    if (!hero || !glow) return;
    if (reducedMotion.matches || !finePointer.matches) return;

    let ticking = false;
    let x = 0;
    let y = 0;

    const paint = () => {
      ticking = false;
      const rect = hero.getBoundingClientRect();
      glow.style.left = `${x - rect.left}px`;
      glow.style.top = `${y - rect.top}px`;
    };

    hero.addEventListener(
      "pointermove",
      (event) => {
        x = event.clientX;
        y = event.clientY;
        if (ticking) return;
        ticking = true;
        window.requestAnimationFrame(paint);
      },
      { passive: true }
    );
  };

  const initGallery = () => {
    const track = doc.getElementById("gallery-track");
    const prev = doc.getElementById("gallery-prev");
    const next = doc.getElementById("gallery-next");
    const bar = doc.getElementById("gallery-progress-bar");
    if (!track) return;

    const cards = Array.from(track.querySelectorAll(".shot-card"));
    if (!cards.length) return;

    const step = () => {
      const first = cards[0];
      const second = cards[1];
      const gap = second ? second.offsetLeft - first.offsetLeft - first.offsetWidth : 17;
      return first.offsetWidth + gap;
    };

    const maxScroll = () => Math.max(track.scrollWidth - track.clientWidth, 0);

    const sync = () => {
      if (bar) {
        const ratio = maxScroll() > 0 ? track.scrollLeft / maxScroll() : 1;
        bar.style.width = `${Math.max(ratio * 100, 6)}%`;
      }
      if (prev) prev.disabled = track.scrollLeft <= 2;
      if (next) next.disabled = track.scrollLeft >= maxScroll() - 2;
    };

    const scrollByStep = (direction) => {
      const behavior = reducedMotion.matches ? "auto" : "smooth";
      track.scrollBy({ left: step() * direction, behavior });
    };

    if (prev) prev.addEventListener("click", () => scrollByStep(-1));
    if (next) next.addEventListener("click", () => scrollByStep(1));

    track.addEventListener("scroll", () => {
      window.requestAnimationFrame(sync);
    }, { passive: true });

    track.addEventListener("keydown", (event) => {
      if (event.key === "ArrowRight") {
        event.preventDefault();
        scrollByStep(1);
      } else if (event.key === "ArrowLeft") {
        event.preventDefault();
        scrollByStep(-1);
      }
    });

    window.addEventListener("resize", sync, { passive: true });
    sync();
  };

  const initActiveNav = () => {
    const links = Array.from(doc.querySelectorAll(".nav a[href^='#']"));
    if (!links.length || !("IntersectionObserver" in window)) return;

    const sections = links
      .map((link) => doc.querySelector(link.getAttribute("href")))
      .filter(Boolean);

    if (!sections.length) return;

    const visible = new Map();

    const observer = new IntersectionObserver(
      (entries) => {
        entries.forEach((entry) => {
          if (entry.isIntersecting) visible.set(entry.target.id, entry.intersectionRatio);
          else visible.delete(entry.target.id);
        });

        let activeId = null;
        let best = 0;
        visible.forEach((ratio, id) => {
          if (ratio > best) {
            best = ratio;
            activeId = id;
          }
        });

        links.forEach((link) => {
          if (link.getAttribute("href") === `#${activeId}`) link.setAttribute("aria-current", "page");
          else link.removeAttribute("aria-current");
        });
      },
      { rootMargin: "-45% 0px -45% 0px", threshold: [0, 0.2, 0.5, 1] }
    );

    sections.forEach((section) => observer.observe(section));
  };

  const initYear = () => {
    const year = doc.getElementById("year");
    if (year) year.textContent = String(new Date().getFullYear());
  };

  const initSmoothAnchors = () => {
    doc.addEventListener("click", (event) => {
      const link = event.target.closest("a[href^='#']");
      if (!link) return;
      const id = link.getAttribute("href");
      if (!id || id === "#") return;
      const target = doc.querySelector(id);
      if (!target) return;
      event.preventDefault();
      const behavior = reducedMotion.matches ? "auto" : "smooth";
      target.scrollIntoView({ behavior, block: "start" });
      if (history.replaceState) history.replaceState(null, "", id);
      target.setAttribute("tabindex", "-1");
      target.focus({ preventScroll: true });
    });
  };

  applyPlatform(detectPlatform());
  initHeader();
  initMenu();
  initReveal();
  initParallax();
  initPointerGlow();
  initGallery();
  initActiveNav();
  initYear();
  initSmoothAnchors();
})();
