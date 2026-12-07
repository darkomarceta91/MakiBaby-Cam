export type AppView =
  | 'welcome'
  | 'pairing'
  | 'camera'
  | 'parent'
  | 'tv'
  | 'history'
  | 'settings'
  | 'admin';

export type DeviceRole = 'CAMERA' | 'PARENT_MOBILE' | 'PARENT_TV';

export type QualityPreset = 'HIGH' | 'MEDIUM' | 'LOW' | 'AUTO';

export type ConnectionRoute =
  | 'DISCONNECTED'
  | 'CONNECTING'
  | 'DIRECT_P2P'
  | 'TURN_RELAY'
  | 'RECONNECTING';

export interface CameraRoomIdentity {
  roomId: string;
  roomName: string;
}

export interface PairedDevice {
  roomId: string;
  roomName: string;
  deviceName: string;
  pairedAt: number;
}

export interface RoomViewerDevice {
  deviceId: string;
  deviceName: string;
  deviceType: string;
  role: DeviceRole | 'CAST_RECEIVER';
  online: boolean;
  watching: boolean;
  connectedAt: number | null;
  approvedAt: number;
  lastSeen: number;
}

export interface PendingAccessRequest {
  deviceId: string;
  deviceName: string;
  deviceType: string;
  role: DeviceRole | 'CAST_RECEIVER';
  requestedAt: number;
}

export interface BlockedRoomDevice {
  deviceId: string;
  deviceName: string;
  deviceType: string;
  role: DeviceRole | 'CAST_RECEIVER';
  blockedAt: number;
}

export interface RemoteBackendConfig {
  signalingWsUrl: string;
  apiBaseUrl: string;
  iceEndpoint: string;
  castAppId: string;
  castEnabled: boolean;
  castReceiverUrl: string;
  turnConfigured: boolean;
  minSupportedVersionCode: number;
  serverTime: number;
}

export interface MonitorSettings {
  signalingUrl: string;
  stunUrl: string;
  turnUrl: string;
  turnUsername: string;
  turnPassword: string;
  soundSensitivity: number;
  motionSensitivity: number;
  alertCooldownSec: number;
  soundAlertsEnabled: boolean;
  motionAlertsEnabled: boolean;
  localCryDetectionEnabled: boolean;
  autoDimCameraScreen: boolean;
  defaultQuality: QualityPreset;
}

export interface SleepSession {
  id: string;
  startTime: number;
  endTime: number | null;
  role: 'camera' | 'parent' | 'tv';
  deviceName: string;
  soundAlerts: number;
  motionAlerts: number;
  interruptions: number;
  startBattery: number | null;
  endBattery: number | null;
}

export interface TelemetryPayload {
  batteryPercent: number | null;
  isCharging: boolean | null;
  networkType: string;
  soundLevel: number;
  motionLevel: number;
  nightMode: boolean;
  quality: QualityPreset;
  cryingDetected: boolean;
}

export interface ConnectionMetrics {
  route: ConnectionRoute;
  rttMs: number | null;
  bitrateKbps: number | null;
  localNetwork: string;
}

export interface AlertItem {
  id: string;
  kind: 'SOUND' | 'CRY_DETECTED' | 'MOTION';
  message: string;
  timestamp: number;
}
