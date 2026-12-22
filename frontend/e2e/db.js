import { execFileSync } from 'node:child_process'
import { resolve } from 'node:path'

// The local docker Postgres (docker-compose.yml). psql must be on PATH.
// Playwright runs from frontend/ (where its config lives), so the repo root is one level up.
const repoRoot = resolve(process.cwd(), '..')
const connection = ['-h', 'localhost', '-p', '5433', '-U', 'postgres', '-d', 'staydesk_dev', '-v', 'ON_ERROR_STOP=1', '-q']

function psql(args) {
    execFileSync('psql', [...connection, ...args], {
        cwd: repoRoot,
        env: { ...process.env, PGPASSWORD: 'local_password' },
        stdio: ['ignore', 'ignore', 'inherit']
    })
}

export function runSqlFile(path) {
    psql(['-f', path])
}

export function runSql(sql) {
    psql(['-c', sql])
}
