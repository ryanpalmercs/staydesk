import { useState } from 'react'
import { useFeatureFlags } from "../hooks/useFeatureFlags"
import { NavLink, Outlet } from 'react-router-dom'
import { Clock, BedDouble, CalendarDays, DollarSign, LogOut, LayoutDashboard, Menu, Settings, Users, UserSearch, BarChart2, Wrench, User, ClipboardList, Calendar, Sparkles, Package } from 'lucide-react'
import { useAuth } from '../contexts/AuthContext'
import DoorAccessToast from './DoorAccessToast'
import LowStockToast from './LowStockToast'
import './Layout.css'

export default function Layout() {
    const { role, signOut, user, displayName } = useAuth()
    const { flags } = useFeatureFlags()
    const [drawerOpen, setDrawerOpen] = useState(false)

    const closeDrawer = () => setDrawerOpen(false)

    const adminOnly = role === 'ADMIN'
    const showRooms = ['ADMIN', 'MANAGER', 'FRONT_DESK'].includes(role)
    const showDashboard = ['ADMIN', 'MANAGER', 'FRONT_DESK', 'HOUSEKEEPING'].includes(role)
    // Housekeeping staff's dashboard is the housekeeping board; with it off they have no dashboard (#528).
    const showDashboardLink = showDashboard && (role !== 'HOUSEKEEPING' || flags.housekeepingEnabled)
    const showReservations = ['ADMIN', 'MANAGER', 'FRONT_DESK'].includes(role)
    const showIncidentCharges = ['ADMIN', 'MANAGER'].includes(role)
    const showHousekeeping = flags.housekeepingEnabled && ['ADMIN', 'MANAGER'].includes(role)
    const showInventory = flags.inventoryEnabled && ['ADMIN', 'MANAGER', 'HOUSEKEEPING'].includes(role)
    const showTimesheet = !adminOnly

    return (
        <div className="layout">

            {showReservations && <DoorAccessToast />}
            {flags.inventoryEnabled && ['ADMIN', 'MANAGER'].includes(role) && <LowStockToast />}

            {/* Mobile top bar — hidden on desktop */}
            <div className="mobile-topbar">
                <span className="nav-logo">Stay<span>Desk</span></span>
                <button className="hamburger" onClick={() => setDrawerOpen(true)} aria-label="Open menu">
                    <span /><span /><span />
                </button>
            </div>

            {/* Backdrop */}
            <div
                className={`drawer-overlay ${drawerOpen ? 'open' : ''}`}
                onClick={closeDrawer}
            />

            {/* Sidebar */}
            <aside className={`sidebar ${drawerOpen ? 'open' : ''}`}>
                <div className="sidebar-header">
                    <span className="nav-logo">Stay<span>Desk</span></span>
                </div>
                <nav className="sidebar-nav">
                    {showDashboard && (
                        <>
                        {showDashboardLink && (
                        <NavLink to={role === 'HOUSEKEEPING' ? '/housekeeping' : '/'} end className={({ isActive }) => isActive ? 'active' : ''} onClick={closeDrawer}>
                            <LayoutDashboard size={18} />
                            <span>Dashboard</span>
                        </NavLink>
                        )}
                        <NavLink to="/calendar" className={({ isActive }) => isActive ? 'active' : ''} onClick={closeDrawer}>
                            <Calendar size={18} />
                            <span>Calendar</span>
                        </NavLink>
                        </>
                    )}
                    {showTimesheet && (
                        <NavLink to={`/timesheet/${user?.id}`} className={({ isActive }) => isActive ? 'active' : ''} onClick={closeDrawer}>
                            <Clock size={18} />
                            <span>Timesheet</span>
                        </NavLink>
                    )}
                    {showRooms && (
                        <NavLink to="/rooms" className={({ isActive }) => isActive ? 'active' : ''} onClick={closeDrawer}>
                            <BedDouble size={18} />
                            <span>Rooms</span>
                        </NavLink>
                    )}
                    {showHousekeeping && (
                        <NavLink to="/housekeeping" className={({ isActive }) => isActive ? 'active' : ''} onClick={closeDrawer}>
                            <Sparkles size={18} />
                            <span>Housekeeping</span>
                        </NavLink>
                    )}
                    {showInventory && (
                        <NavLink to="/inventory" className={({ isActive }) => isActive ? 'active' : ''} onClick={closeDrawer}>
                            <Package size={18} />
                            <span>Inventory</span>
                        </NavLink>
                    )}
                    {showReservations && (
                        <NavLink to="/reservations" className={({ isActive }) => isActive ? 'active' : ''} onClick={closeDrawer}>
                            <CalendarDays size={18} />
                            <span>Reservations</span>
                        </NavLink>
                    )}
                    {showReservations && (
                        <NavLink to="/guests" className={({ isActive }) => isActive ? 'active' : ''} onClick={closeDrawer}>
                            <UserSearch size={18} />
                            <span>Guests</span>
                        </NavLink>
                    )}
                    {showIncidentCharges && (
                        <NavLink to="/incident-charges" className={({ isActive }) => isActive ? 'active' : ''} onClick={closeDrawer}>
                            <Wrench size={18} />
                            <span>Incident Charges</span>
                        </NavLink>
                    )}
                    {adminOnly && (
                        <>
                            <NavLink to="/employees" className={({ isActive }) => isActive ? 'active' : ''} onClick={closeDrawer}>
                                <Users size={18} />
                                <span>Employees</span>
                            </NavLink>
                            <NavLink to="/payroll" className={({ isActive }) => isActive ? 'active' : ''} onClick={closeDrawer}>
                                <DollarSign size={18} />
                                <span>Payroll</span>
                            </NavLink>
                            <NavLink to="/paper-stay" className={({ isActive }) => isActive ? 'active' : ''} onClick={closeDrawer}>
                                <ClipboardList size={18} />
                                <span>Enter Paper Stay</span>
                            </NavLink>
                        </>
                    )}
                </nav>
                <div className="sidebar-bottom">
                    {displayName && <div className="sidebar-user">
                        <User size={18}/>
                        <span>{displayName}</span>
                    </div>
                    }
                    {adminOnly && (
                        <NavLink to="/reports" className={({ isActive }) => isActive ? 'active' : ''} onClick={closeDrawer}>
                            <BarChart2 size={18} />
                            <span>Reports</span>
                        </NavLink>
                    )}

                    {adminOnly && (
                        <NavLink to="/settings" className={({ isActive }) => isActive ? 'active' : ''} onClick={closeDrawer}>
                            <Settings size={18} />
                            <span>Settings</span>
                        </NavLink>
                    )}
                    <button className="sidebar-signout" onClick={signOut}>
                        <LogOut size={18} />
                        <span>Sign out</span>
                    </button>
                </div>
            </aside>

            <main className="main-content">
                <Outlet />
            </main>
        </div>
    )
}