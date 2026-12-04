import type { CapacitorConfig } from "@capacitor/cli";

const config: CapacitorConfig = {
  appId: "org.decentralized.activityfeed",
  appName: "Activity Feed",
  webDir: "dist",
  server: {
    // Serve bundled web assets over https://localhost on Android for Web Crypto & IndexedDB stability
    androidScheme: "https",
  },
  plugins: {
    // Keep global fetch patching disabled so WebView streaming/WSS stays untouched;
    // BlossomBlobStore explicitly opts into CapacitorHttp via createCapacitorHttpFetch().
    CapacitorHttp: {
      enabled: false,
    },
    // iOS App Group shared with the Share Extension target (must match Xcode Signing & Capabilities)
    CapacitorShareTarget: {
      appGroupId: "group.org.decentralized.activityfeed",
    },
  },
};

export default config;
