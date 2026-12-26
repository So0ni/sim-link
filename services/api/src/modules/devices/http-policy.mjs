export function authenticateDevice(devices, request) {
  const token = request.headers.authorization?.match(/^Bearer ([\w-]{43})$/)?.[1];
  return devices.authenticate(token);
}
