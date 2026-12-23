import { InjectionToken } from '@angular/core';

/** Runtime settings, read from /config.json so that one build serves every environment. */
export interface AppConfig {
  gatewayUrl: string;
  keycloakUrl: string;
  realm: string;
  clientId: string;
}

export const APP_CONFIG = new InjectionToken<AppConfig>('APP_CONFIG');

export async function loadConfig(): Promise<AppConfig> {
  const response = await fetch('/config.json', { cache: 'no-store' });
  if (!response.ok) {
    throw new Error('config.json introuvable');
  }
  const config = (await response.json()) as AppConfig;
  for (const key of ['gatewayUrl', 'keycloakUrl', 'realm', 'clientId'] as const) {
    if (!config[key]) {
      throw new Error(`config.json : ${key} manquant`);
    }
  }
  const sansBarre = (url: string) => url.replace(/\/+$/, '');
  return { ...config, gatewayUrl: sansBarre(config.gatewayUrl), keycloakUrl: sansBarre(config.keycloakUrl) };
}
