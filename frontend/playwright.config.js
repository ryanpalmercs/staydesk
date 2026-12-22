import { defineConfig, devices } from '@playwright/test'
import { loadEnv } from 'vite'

// Smoke tests for the front-desk flows, run against the local full stack: the docker Postgres,
// the backend with the local profile, and the Vite dev server. Sign-in uses a beta Supabase test
// user from frontend/.env.e2e.local (E2E_EMAIL, E2E_PASSWORD); nothing here touches beta or prod
// data. See e2e/README.md.
const env = loadEnv('e2e', process.cwd(), ['E2E_', 'VITE_'])
Object.assign(process.env, env)

export default defineConfig({
    testDir: './e2e',
    // The tests share one database, so they run one at a time.
    workers: 1,
    fullyParallel: false,
    retries: 0,
    timeout: 60_000,
    expect: { timeout: 10_000 },
    reporter: [['list'], ['html', { open: 'never' }]],
    use: {
        baseURL: 'https://localhost:5174',
        ignoreHTTPSErrors: true,
        // Wide enough that the date picker shows two months.
        viewport: { width: 1440, height: 900 },
        trace: 'retain-on-failure',
        screenshot: 'only-on-failure'
    },
    projects: [
        { name: 'setup', testMatch: /global\.setup\.js/ },
        {
            name: 'smoke',
            testMatch: /.*\.spec\.js/,
            dependencies: ['setup'],
            use: { ...devices['Desktop Chrome'], viewport: { width: 1440, height: 900 }, storageState: 'e2e/.auth/admin.json' }
        }
    ],
    webServer: [
        {
            command: 'bash e2e/start-backend.sh',
            url: 'http://localhost:8080/actuator/health',
            // A cold Gradle on CI takes a while to compile and boot.
            timeout: process.env.CI ? 420_000 : 180_000,
            reuseExistingServer: true,
            // Backend logs are kept on CI, where there's no other way to see why it failed.
            stdout: process.env.CI ? 'pipe' : 'ignore',
            stderr: 'pipe'
        },
        {
            command: 'npm run dev',
            url: 'https://localhost:5174',
            ignoreHTTPSErrors: true,
            timeout: 60_000,
            reuseExistingServer: true
        }
    ]
})
