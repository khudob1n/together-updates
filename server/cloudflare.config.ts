import { bindings, defineConfig, exports } from 'cf/config'

export default defineConfig({
  worker: {
    name: 'together-api',
    entrypoint: './src/worker.js',
    compatibilityDate: '2026-12-09',
    env: {
      BREVO_API_KEY: bindings.secret(),
      EMAIL_FROM: bindings.secret(),
      ALLOWED_EMAILS: bindings.secret(),
      OTP_SECRET: bindings.secret(),
      PHONE_ID_SECRET: bindings.secret(),
      UCALLER_KEY: bindings.secret(),
      UCALLER_SERVICE_ID: bindings.secret(),
      TELEGRAM_CLIENT_ID: bindings.secret(),
      TELEGRAM_CLIENT_SECRET: bindings.secret(),
    },
    exports: {
      TogetherPair: exports.durableObject({ storage: 'sqlite' }),
    },
  },
})
