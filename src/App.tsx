import { useEffect, useState } from 'react';
import { AppView, DeviceRole, MonitorSettings, PairedDevice } from './types/monitor';
import {
  detectBrowserTvCapabilities,
  getPairedDevices,
  getRegisteredDeviceRole,
  getSettings,
  saveRegisteredDeviceRole,
  updatePairedRoomName,
} from './utils/storage';
import { Header } from './components/Header';
import { WelcomeView } from './components/WelcomeView';
import { PairingView } from './components/PairingView';
import { CameraView } from './components/CameraView';
import { ParentView } from './components/ParentView';
import { TvMonitorView } from './components/TvMonitorView';
import { HistoryView } from './components/HistoryView';
import { SettingsView } from './components/SettingsView';
import { AdminView } from './components/AdminView';

export function App() {
  const isNativeTv = detectBrowserTvCapabilities().isTv;
  const [rememberedRole, setRememberedRole] = useState<DeviceRole | null>(() =>
    getRegisteredDeviceRole()
  );
  const [savedDevices, setSavedDevices] = useState<PairedDevice[]>(() => getPairedDevices());
  const [activeParentDevice, setActiveParentDevice] = useState<PairedDevice | null>(
    () => getPairedDevices()[0] ?? null
  );
  const [pairingInitialTab, setPairingInitialTab] = useState<'camera' | 'parent'>('camera');
  const [settings, setSettings] = useState<MonitorSettings>(() => getSettings());
  const [adminToken, setAdminToken] = useState<string | null>(null);

  const [view, setView] = useState<AppView>(() => {
    if (isNativeTv) return 'tv';
    const role = getRegisteredDeviceRole();
    const devices = getPairedDevices();
    if (role === 'PARENT_MOBILE' && devices.length > 0) return 'parent';
    return 'welcome';
  });

  useEffect(() => {
    if (isNativeTv && view !== 'tv') {
      setView('tv');
    }
  }, [isNativeTv, view]);

  function handleStartCamera() {
    if (isNativeTv) return;
    const saved = saveRegisteredDeviceRole('CAMERA');
    setRememberedRole(saved);
    setView('camera');
  }

  function handleStartParent(device?: PairedDevice) {
    if (isNativeTv) {
      setView('tv');
      return;
    }
    const target = device || savedDevices[0] || null;
    if (!target) {
      setPairingInitialTab('parent');
      setView('pairing');
      return;
    }
    const saved = saveRegisteredDeviceRole('PARENT_MOBILE');
    setRememberedRole(saved);
    setActiveParentDevice(target);
    setView('parent');
  }

  function handleRoomRenamed(roomId: string, newRoomName: string) {
    const updated = updatePairedRoomName(roomId, newRoomName);
    setSavedDevices(updated);
    setActiveParentDevice((prev) =>
      prev && prev.roomId === roomId
        ? {
            ...prev,
            roomName: newRoomName,
            deviceName: prev.deviceName === prev.roomName ? newRoomName : prev.deviceName,
          }
        : prev
    );
  }

  return (
    <div
      className={`min-h-screen w-full max-w-full overflow-x-hidden transition-colors duration-200 ${
        view === 'tv'
          ? 'bg-[#070D1A] text-[#F1F5FB]'
          : 'bg-[#F3F6FB] dark:bg-[#060B16] text-[#0B172A] dark:text-[#F1F5FB] pb-24 md:pb-8'
      }`}
    >
      <Header
        currentView={view}
        lockedRole={rememberedRole}
        onNavigate={(next) => {
          if (next === 'pairing') setPairingInitialTab('camera');
          setView(next);
        }}
      />

      {view === 'welcome' && (
        <WelcomeView
          savedDevices={savedDevices}
          rememberedRole={rememberedRole}
          onStartCamera={handleStartCamera}
          onStartParent={handleStartParent}
          onNavigate={(next) => {
            if (next === 'pairing') setPairingInitialTab('camera');
            setView(next);
          }}
        />
      )}

      {view === 'pairing' && (
        <PairingView
          initialTab={pairingInitialTab}
          savedDevices={savedDevices}
          onDevicesChanged={setSavedDevices}
          onConnectAsParent={(dev) => {
            saveRegisteredDeviceRole('PARENT_MOBILE');
            setRememberedRole('PARENT_MOBILE');
            setActiveParentDevice(dev);
            setView('parent');
          }}
          onStartAsCamera={handleStartCamera}
        />
      )}

      {view === 'camera' && (
        <CameraView settings={settings} onExit={() => setView('welcome')} />
      )}

      {view === 'parent' && activeParentDevice && (
        <ParentView
          device={activeParentDevice}
          settings={settings}
          onExit={() => setView('welcome')}
          onDeviceRevoked={() => {
            setSavedDevices(getPairedDevices());
            setView('welcome');
          }}
          onRoomRenamed={handleRoomRenamed}
        />
      )}

      {view === 'tv' && (
        <TvMonitorView
          savedDevices={savedDevices}
          settings={settings}
          isNativeTvLocked={isNativeTv}
          onDevicesChanged={setSavedDevices}
          onExit={() => setView('welcome')}
        />
      )}

      {view === 'history' && <HistoryView />}

      {view === 'settings' && (
        <SettingsView
          settings={settings}
          rememberedRole={rememberedRole}
          onUpdateSettings={setSettings}
          onRoleReset={() => setRememberedRole(null)}
          onOpenAdminPanel={(token) => {
            setAdminToken(token);
            setView('admin');
          }}
        />
      )}

      {view === 'admin' && adminToken && (
        <AdminView
          adminToken={adminToken}
          settings={settings}
          onUpdateSettings={setSettings}
          onExitAdmin={() => {
            setAdminToken(null);
            setView('settings');
          }}
        />
      )}
    </div>
  );
}

export default App;
