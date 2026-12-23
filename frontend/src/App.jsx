import { BrowserRouter, Routes, Route, Navigate } from 'react-router-dom'
import { TriangleAlert } from 'lucide-react'
import { AuthProvider } from './contexts/AuthContext'
import Hotjar from '@hotjar/browser'
import ProtectedRoute from './components/ProtectedRoute'
import IdleTimeoutGuard from './components/IdleTimeoutGuard'
import Layout from './components/Layout'
import ReleaseBanner from './components/ReleaseBanner'
import LoginPage from './pages/LoginPage'
import RoomsPage from './pages/RoomsPage'
import ReservationsPage from './pages/ReservationsPage'
import PayrollPage from './pages/PayrollPage'
import DashboardPage from './pages/DashboardPage'
import HousekeepingDashboardPage from './pages/HousekeepingDashboardPage'
import HomeRedirect from './components/HomeRedirect'
import InventoryPage from './pages/InventoryPage'
import SettingsPage from './pages/SettingsPage'
import EmployeesPage from './pages/EmployeesPage'
import { useEffect, useState } from 'react'
import api from './api/baseApi'
import TimesheetPage from './pages/TimesheetPage'
import ReportsPage from './pages/ReportsPage'
import RoomAccessLogPage from './pages/RoomAccessLogPage'
import GuestProfilePage from './pages/GuestProfilePage'
import GuestsPage from './pages/GuestsPage'
import PrivacyPolicyPage from './pages/PrivacyPolicy'
import SmsTermsPage from './pages/SmsTermsPage'
import TermsOfServicePage from './pages/TermsOfServicePage'
import WelcomeGate from './components/WelcomeGate'
import FeatureRoute from './components/FeatureRoute'
import BookingPage from './pages/BookingPage'
import RemoteCheckInPage from './pages/RemoteCheckInPage'
import PendingIncidentChargesPage from './pages/PendingIncidentChargesPage'
import PaperStayPage from './pages/PaperStayPage'
import CalendarPage from './pages/CalendarPage'

const HOTJAR_ID = import.meta.env.VITE_HOTJAR_ID
const HOTJAR_VERSION = 6
// Hosts whose root path shows the customer-facing WelcomePage rather than the staff dashboard.
const MARKETING_HOSTNAMES = ['www.martinhousemotel.com', 'martinhousemotel.com', 'beta.martinhousemotel.com']
// Only the real production marketing hosts, not beta.martinhousemotel.com -- beta is on
// MARKETING_HOSTNAMES purely for routing and still needs the TEST SYSTEM banner below.
const REAL_MARKETING_HOSTNAMES = ['www.martinhousemotel.com', 'martinhousemotel.com']
const PRODUCTION_HOSTNAME = 'admin.martinhousemotel.com'


export default function App() {
    const [wakingUp, setWakingUp] = useState(false)
    const isMarketingHost = MARKETING_HOSTNAMES.includes(window.location.hostname)
    const isRealMarketingHost = REAL_MARKETING_HOSTNAMES.includes(window.location.hostname)
    // Whitelist production by exact hostname rather than blacklist beta/dev, so this defaults to
    // showing the warning (safer) on anything unexpected - a new preview URL, a renamed branch host.
    // The public marketing site is also real production, just not the admin tool - excluded too.
    const isTestSystem = import.meta.env.DEV
        || (!isRealMarketingHost && window.location.hostname !== PRODUCTION_HOSTNAME)

    useEffect(() => {
        if (HOTJAR_ID) {
            Hotjar.init(parseInt(HOTJAR_ID), HOTJAR_VERSION)
        }
    }, [])

    useEffect(() => {
        const timer = setTimeout(() => setWakingUp(true), 0)
        api.get('/actuator/health')
            .then(() => { clearTimeout(timer); setWakingUp(false) })
            .catch(() => { clearTimeout(timer); setWakingUp(false) })
        return () => clearTimeout(timer)
    }, [])

    return (
        // height:100vh here + flex:1/minHeight:0 below (rather than letting the routed page claim
        // its own 100vh) is what keeps the banner from pushing page content taller than the actual
        // viewport - Layout's sidebar (and its sign-out button) would otherwise overflow off screen.
        <div style={{ display: 'flex', flexDirection: 'column', height: '100vh' }}>
            {isTestSystem && (
                <div style={{
                    position: 'sticky', top: 0, zIndex: 9999, width: '100%', textAlign: 'center',
                    padding: '6px 12px', fontWeight: 700, letterSpacing: '0.05em', fontSize: '0.85rem',
                    color: '#fff', background: '#b91c1c', display: 'flex', alignItems: 'center',
                    justifyContent: 'center', gap: '0.5rem', flexShrink: 0,
                    animation: 'test-system-flash 1.4s ease-in-out infinite'
                }}>
                    <style>{'@keyframes test-system-flash { 0%, 100% { opacity: 1; } 50% { opacity: 0.55; } }'}</style>
                    <TriangleAlert size={24} /> TEST SYSTEM — NOT THE LIVE PROPERTY SYSTEM <TriangleAlert size={24} />
                </div>
            )}
            <ReleaseBanner />
            {wakingUp && (
                <div className="waking-up-banner">
                    Server waking up, please wait...
                </div>
            )}
            <div style={{ flex: 1, minHeight: 0 }}>
                <BrowserRouter>
                    <AuthProvider>
                        <IdleTimeoutGuard>
                            <Routes>
                                <Route path="/login" element={<LoginPage />} />
                                <Route path="/privacy-policy" element={<PrivacyPolicyPage />} />
                                <Route path="/sms-terms" element={<SmsTermsPage />} />
                                <Route path="/terms" element={<TermsOfServicePage />} />
                                <Route path="/welcome" element={<WelcomeGate />} />
                                <Route path="/book" element={<FeatureRoute flag="onlineBookingEnabled"><BookingPage /></FeatureRoute>} />
                                <Route path="/remote-check-in/:token" element={<FeatureRoute flag="remoteCheckInEnabled"><RemoteCheckInPage /></FeatureRoute>} />
                                {isMarketingHost ? (
                                    <Route path="/" element={<WelcomeGate />} />
                                ) : (
                                    <>
                                        <Route element={<ProtectedRoute />}>
                                            <Route element={<Layout />}>
                                                <Route path="/" element={<DashboardPage />} />
                                                <Route path="/calendar" element={<CalendarPage />} />
                                                <Route path="/rooms" element={<RoomsPage />} />
                                                <Route path="/reservations" element={<ReservationsPage />} />
                                                <Route path="/timesheet/:id" element={<TimesheetPage />} />
                                                <Route path="/guest/:id" element={<GuestProfilePage />} />
                                                <Route path="/guests" element={<GuestsPage />} />
                                            </Route>
                                        </Route>
                                        <Route element={<ProtectedRoute allowedRoles={['HOUSEKEEPING', 'ADMIN', 'MANAGER']} />}>
                                            <Route element={<Layout />}>
                                                <Route path="/housekeeping" element={<FeatureRoute flag="housekeepingEnabled" fallback={<HomeRedirect />}><HousekeepingDashboardPage /></FeatureRoute>} />
                                                <Route path="/inventory" element={<FeatureRoute flag="inventoryEnabled"><InventoryPage /></FeatureRoute>} />
                                            </Route>
                                        </Route>
                                        <Route element={<ProtectedRoute allowedRoles={['ADMIN']} />}>
                                            <Route element={<Layout />}>
                                                <Route path="/employees" element={<EmployeesPage />} />
                                                <Route path="/payroll" element={<PayrollPage />} />
                                                <Route path="/settings" element={<SettingsPage />} />
                                                <Route path="/reports" element={<ReportsPage />} />
                                                <Route path="/rooms/:id/access-log" element={<RoomAccessLogPage />} />
                                                <Route path="/backlog-check-in" element={<Navigate to="/paper-stay" replace />} />
                                                <Route path="/paper-stay" element={<PaperStayPage />} />
                                            </Route>
                                        </Route>
                                        <Route element={<ProtectedRoute allowedRoles={['ADMIN', 'MANAGER']} />}>
                                            <Route element={<Layout />}>
                                                <Route path="/incident-charges" element={<PendingIncidentChargesPage />} />
                                            </Route>
                                        </Route>
                                    </>
                                )}
                            </Routes>
                        </IdleTimeoutGuard>
                    </AuthProvider>
                </BrowserRouter>
            </div>
        </div>
    )
}