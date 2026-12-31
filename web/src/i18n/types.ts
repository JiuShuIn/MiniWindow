export type Locale = 'zh-cn' | 'en';

export type FeatureCardKey = 'sidebar' | 'dock' | 'multi' | 'launch' | 'framerate' | 'appearance';

export interface FeatureCardItem {
  key: FeatureCardKey;
  index: string;
  title: string;
  description: string;
  alt: string;
  videoSrc?: string;
}

export interface RequirementItem {
  label: string;
  value: string;
  detail: string;
}

export interface CinemaAct {
  id: 'open' | 'rotate' | 'mini' | 'fullscreen';
  backdropWord: string;
  titleLines: [string, string];
  description: string;
}

export interface CinemaCopy {
  title: string;
  tagline: string;
  scrollHint: string;
  screenAlts: {
    full: string;
    float: string;
    endFull: string;
  };
  acts: CinemaAct[];
  staticFallbackNote: string;
  downloadCta: string;
  docsCta: string;
}

export interface SiteCopy {
  meta: {
    title: string;
    description: string;
  };
  nav: {
    overview: string;
    docs: string;
    docsHref: string;
    download: string;
    downloadHref: string;
    langLabel: string;
    langFullLabel: string;
    langHref: string;
    themeToggle: string;
    autoLabel: string;
    autoShortLabel: string;
    lightLabel: string;
    darkLabel: string;
    openMenu: string;
    closeMenu: string;
    languageTitle: string;
    themeTitle: string;
    github: string;
    githubRepo: string;
    githubDeveloper: string;
    githubRepoMobile: string;
    githubDeveloperMobile: string;
  };
  cinema: CinemaCopy;
  features: {
    eyebrow: string;
    title: string;
    prevLabel: string;
    nextLabel: string;
    dotLabel: string;
    playLabel: string;
    pauseLabel: string;
    cards: FeatureCardItem[];
  };
  requirements: {
    eyebrow: string;
    title: string;
    items: RequirementItem[];
    guideLabel: string;
    guideHref: string;
    faqLabel: string;
    faqHref: string;
  };
  download: {
    title: string;
    subtitle: string;
    primaryBtn: string;
    primaryHref: string;
    githubBtn: string;
  };
  downloadPage: {
    meta: {
      title: string;
      description: string;
    };
    eyebrow: string;
    title: string;
    latestLabel: string;
    publishedPrefix: string;
    fallbackHint: string;
    apkBtn: string;
    sourceBtn: string;
    githubReleaseBtn: string;
    installGuideLabel: string;
    installGuideHref: string;
    changelogHeading: string;
    buildLogLabel: string;
    buildLogHref: string;
    olderHeading: string;
    olderBody: string;
    olderBtn: string;
    historyHref: string;
    historyMeta: {
      title: string;
      description: string;
    };
    historyTitle: string;
    historyBackLabel: string;
    historyDownloadBtn: string;
    historyLatestBadge: string;
    historyPrereleaseBadge: string;
    historyFallbackHint: string;
  };
  footer: {
    authorLabel: string;
  };
}
