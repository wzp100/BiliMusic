import type { CapacitorConfig } from '@capacitor/cli'

const config: CapacitorConfig = {
  appId: 'com.hanversion.bilimusic',
  appName: 'BiliMusic',
  webDir: 'dist',
  server: {
    hostname: 'app.bilimusic.local',
    androidScheme: 'https',
  },
  plugins: {
    CapacitorHttp: {
      enabled: true,
    },
  },
  android: {
    allowMixedContent: false,
  },
}

export default config
