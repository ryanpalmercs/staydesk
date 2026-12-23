// Where someone lands after signing in, or when a page they can't use sends them home. Housekeeping
// staff land on the housekeeping board, or on their timesheet (to clock in) while it's off (#528).
export function homePath(role, flags, userId) {
    if (role === 'HOUSEKEEPING') {
        return flags.housekeepingEnabled ? '/housekeeping' : `/timesheet/${userId}`
    }
    return '/'
}
