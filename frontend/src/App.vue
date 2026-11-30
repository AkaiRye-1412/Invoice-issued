<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import ConfigPanel from './components/ConfigPanel.vue'
import { ApiError } from './api/client'
import { health } from './api/system'
import { useConfigStore } from './stores/config'
import { useGrabStore } from './stores/grab'

const store = useGrabStore()
const config = useConfigStore()
const logVisible = ref(false)

onMounted(async () => {
  // 后端没起来时先别打后续接口：一个请求弹一个「HTTP 500」只会淹掉真正的原因。
  if (!(await probeBackend())) return
  // 配置先读：首屏要能判断"是否有未保存修改"，再决定开始按钮的提示（06 §3.1 第 1 步）
  await config.init()
  await store.init()
})

/** 探一次后端存活；连不通就只提示一句，页面保持"未连接"的只读态。 */
async function probeBackend(): Promise<boolean> {
  try {
    await health()
    return true
  } catch (error) {
    ElMessage.error(
      error instanceof ApiError && error.code !== 0 && error.message.includes('未连接')
        ? error.message
        : '后端服务未连接，请先启动后端（scripts/dev-run.ps1）'
    )
    return false
  }
}

async function openLog(): Promise<void> {
  await store.loadLog()
  logVisible.value = true
}

/**
 * 06 §3.1 守卫顺序：未保存 → 本地校验 → 再订阅 SSE 并 start。
 * 第 1 步必须优先：用户改了邮箱没保存时，"请先保存"才是真正的原因。
 */
async function onStart(): Promise<void> {
  if (config.dirty) {
    ElMessage.warning('有未保存的配置修改，请先「保存配置」再开始抓取')
    return
  }
  const message = config.validate()
  if (message) {
    ElMessage.error(message)
    return
  }
  await store.start()
}
</script>

<template>
  <div class="app">
    <header class="head">
      <div>
        <h1>发票抓取</h1>
        <p class="sub">M6：真实抓取（QQ 邮箱 IMAP），配置可保存（授权码 DPAPI 加密）</p>
      </div>
      <el-tag :type="store.connected ? 'success' : 'info'" effect="plain" size="small">
        {{ store.connected ? '后端已连接' : '后端未连接' }}
      </el-tag>
    </header>

    <ConfigPanel />

    <section class="panel">
      <div class="panel-head">
        <h2>抓取</h2>
        <span class="panel-note">手动触发 · 不常驻（R6）</span>
      </div>

      <div class="stage">
        <span class="dot" :class="{ live: !store.canStart }"></span>
        <span class="stage-text">{{ store.stageText }}</span>
      </div>

      <el-progress
        :percentage="store.percent"
        :indeterminate="store.indeterminate"
        :stroke-width="10"
        :show-text="false"
      />

      <div class="counts">
        <div class="count">
          <b>{{ store.progress?.ok ?? store.status.lastResult?.ok ?? 0 }}</b>
          <span>成功</span>
        </div>
        <div class="count">
          <b>{{ store.progress?.fail ?? store.status.lastResult?.fail ?? 0 }}</b>
          <span>失败</span>
        </div>
        <div class="count">
          <b>{{ store.progress?.skip ?? store.status.lastResult?.skip ?? 0 }}</b>
          <span>跳过（已抓过）</span>
        </div>
        <div class="count muted">
          <b>{{ store.progress ? `${store.progress.current} / ${store.progress.total}` : '—' }}</b>
          <span>已处理</span>
        </div>
      </div>

      <div class="actions">
        <el-button v-if="store.canStart" type="primary" @click="onStart">开始抓取</el-button>
        <el-button v-else type="danger" :disabled="store.stopping" @click="store.stop">
          {{ store.stopping ? '正在停止…' : '停止抓取' }}
        </el-button>
        <el-button text @click="openLog">查看日志</el-button>
      </div>

      <p v-if="store.errorText" class="error">{{ store.errorText }}</p>
    </section>

    <p class="foot">
      需求编号按详版 R1–R25；接口契约见 <code>doc/design/04.API接口设计.md</code>。
    </p>

    <el-dialog v-model="logVisible" title="本轮日志" width="560px">
      <p v-if="!store.entries.length" class="empty">本轮还没有产生日志。先点击「开始抓取」。</p>
      <ul v-else class="log-list">
        <li v-for="(entry, index) in store.entries" :key="index" :class="entry.level">
          {{ entry.text }}
        </li>
      </ul>
    </el-dialog>
  </div>
</template>
