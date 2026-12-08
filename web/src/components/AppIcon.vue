<script setup lang="ts">
/**
 * 轻量线性图标（内联 SVG）。
 *
 * 不引入额外图标依赖，统一 stroke 风格与颜色继承（currentColor），
 * 供侧栏导航、工作台指标卡等复用。
 */
withDefaults(
  defineProps<{
    name: string
    size?: number
  }>(),
  { size: 18 }
)

const PATHS: Record<string, string[]> = {
  dashboard: [
    'M4 4h6v6H4zM14 4h6v6h-6zM14 14h6v6h-6zM4 14h6v6H4z'
  ],
  jobs: [
    'M9 7V5a2 2 0 0 1 2-2h2a2 2 0 0 1 2 2v2',
    'M3 7h18v12a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1z',
    'M3 12h18'
  ],
  resume: [
    'M14 3H6a1 1 0 0 0-1 1v16a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1V8z',
    'M14 3v5h5',
    'M8 13h8M8 17h6'
  ],
  claims: [
    'M12 3l7 3v5.5c0 4.3-2.9 7.6-7 9.5-4.1-1.9-7-5.2-7-9.5V6z',
    'M9 12l2 2 4-4'
  ],
  matches: [
    'M12 3v3M12 18v3M3 12h3M18 12h3',
    'M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8z'
  ],
  materials: [
    'M12 3l9 5-9 5-9-5z',
    'M3 12l9 5 9-5',
    'M3 16l9 5 9-5'
  ],
  applications: [
    'M4 5h16v14H4z',
    'M4 9h16',
    'M9 5v14'
  ],
  reviews: [
    'M9 11l3 3 8-8',
    'M20 12v6a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1h9'
  ],
  profile: [
    'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8z',
    'M4 21a8 8 0 0 1 16 0'
  ],
  settings: [
    'M12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6z',
    'M19.4 15a1.7 1.7 0 0 0 .3 1.9l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.9-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.9.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.9 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.9l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.9.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.9-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.9V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z'
  ],
  logout: [
    'M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4',
    'M16 17l5-5-5-5',
    'M21 12H9'
  ],
  menu: ['M4 7h16M4 12h16M4 17h16'],
  arrow: ['M9 18l6-6-6-6'],
  plus: ['M12 5v14M5 12h14'],
  check: ['M5 13l4 4L19 7'],
  upload: ['M12 16V4M7 9l5-5 5 5', 'M4 16v3a1 1 0 0 0 1 1h14a1 1 0 0 0 1-1v-3'],
  target: ['M12 3v3M12 18v3M3 12h3M18 12h3', 'M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8z'],
  shield: ['M12 3l7 3v5.5c0 4.3-2.9 7.6-7 9.5-4.1-1.9-7-5.2-7-9.5V6z'],
  spark: ['M13 2L4 14h6l-1 8 9-12h-6z']
}
</script>

<template>
  <svg
    :width="size"
    :height="size"
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    stroke-width="1.8"
    stroke-linecap="round"
    stroke-linejoin="round"
    aria-hidden="true"
  >
    <path v-for="(d, index) in PATHS[name] ?? PATHS.dashboard" :key="index" :d="d" />
  </svg>
</template>
