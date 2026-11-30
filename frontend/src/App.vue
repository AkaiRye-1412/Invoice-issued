<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useGrabStore } from './stores/grab'

const store = useGrabStore()
const logVisible = ref(false)

onMounted(() => {
  void store.init()
})

async function openLog(): Promise<void> {
  await store.loadLog()
  logVisible.value = true
}
</script>

<template>
  <div class="app">
    <header class="head">
      <div>
        <h1>发票抓取</h1>
        <p class="sub">M0 骨架：进度与汇总走真实接口，下载为模拟数据</p>
      </div>
      <el-tag :type="store.connected ? 'success' : 'info'" effect="plain" size="small">
        {{ store.connected ? '已连接后端' : '未连接' }}
      </el-tag>
    </header>

    <section class="panel">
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
        <el-button v-if="store.canStart" type="primary" @click="store.start">开始抓取</el-button>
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
