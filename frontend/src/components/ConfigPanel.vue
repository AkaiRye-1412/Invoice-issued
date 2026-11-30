<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage, type InputInstance } from 'element-plus'
import { endOfDay, startOfDay, useConfigStore } from '../stores/config'

const store = useConfigStore()
const dirInputRef = ref<InputInstance>()

const fromDate = computed<Date | null>({
  get: () => (store.form.dateFrom === null ? null : new Date(store.form.dateFrom)),
  set: (value) => {
    store.form.dateFrom = value ? startOfDay(value) : null
  }
})

const toDate = computed<Date | null>({
  get: () => (store.form.dateTo === null ? null : new Date(store.form.dateTo)),
  set: (value) => {
    store.form.dateTo = value ? endOfDay(value) : null
  }
})

/** 起始日不能选到结束日之后，结束日不能选到起始日之前（06 X1 的预防式约束）。 */
function disableFrom(date: Date): boolean {
  return store.form.dateTo !== null && startOfDay(date) > store.form.dateTo
}

function disableTo(date: Date): boolean {
  return store.form.dateFrom !== null && endOfDay(date) < store.form.dateFrom
}

function onReset(): void {
  store.resetFilters()
  ElMessage.warning('已恢复默认（筛选条件已清空，尚未保存）')
}

/** 浏览器预览没有系统选择框，把焦点交给输入框，用户能立刻开始粘贴路径。 */
async function onPick(): Promise<void> {
  const opened = await store.pickFolder()
  if (!opened) {
    dirInputRef.value?.focus()
  }
}
</script>

<template>
  <section class="panel">
    <div class="panel-head">
      <h2>配置</h2>
      <span class="panel-note">单账号 · 单套配置（R5）</span>
    </div>

    <p v-if="store.loadError" class="error">
      {{ store.loadError }}
      <el-button link type="primary" @click="store.load">重试</el-button>
    </p>

    <el-form
      v-loading="store.loading"
      label-width="104px"
      label-position="left"
      size="default"
      class="config-form"
      @submit.prevent
    >
      <el-form-item label="邮箱地址" :error="store.errors.mailAccount">
        <el-input
          v-model="store.form.mailAccount"
          placeholder="例如 88888888@qq.com"
          clearable
          autocomplete="off"
        />
      </el-form-item>

      <el-form-item label="授权码" :error="store.authHint">
        <el-input
          v-model="store.form.authCode"
          type="password"
          show-password
          :placeholder="store.authPlaceholder"
          autocomplete="new-password"
        />
      </el-form-item>

      <el-form-item label="发件人" :error="store.errors.sendersText">
        <el-input
          v-model="store.form.sendersText"
          placeholder="多个用逗号分隔，留空 = 不限"
          clearable
        />
      </el-form-item>

      <el-form-item label="主题关键词" :error="store.errors.keywordsText">
        <el-input
          v-model="store.form.keywordsText"
          placeholder="多个用逗号分隔，留空 = 不限（如：发票）"
          clearable
        />
      </el-form-item>

      <el-form-item label="时间范围" :error="store.errors.dateTo">
        <div class="range">
          <el-date-picker
            v-model="fromDate"
            type="date"
            placeholder="起始日期（不限）"
            :disabled-date="disableFrom"
            :clearable="true"
            class="range-item"
          />
          <span class="range-sep">至</span>
          <el-date-picker
            v-model="toDate"
            type="date"
            placeholder="结束日期（不限，含当天）"
            :disabled-date="disableTo"
            :clearable="true"
            class="range-item"
          />
        </div>
      </el-form-item>

      <el-form-item label="保存目录" :error="store.errors.saveDir">
        <div class="dir-row">
          <el-input
            ref="dirInputRef"
            v-model="store.form.saveDir"
            :readonly="store.isDesktop"
            placeholder="请选择保存目录"
          />
          <el-button @click="onPick">选择…</el-button>
        </div>
        <p v-if="!store.isDesktop" class="field-hint">浏览器环境无法弹窗，请直接填写完整路径</p>
      </el-form-item>
    </el-form>

    <div class="config-actions">
      <el-button title="清空筛选条件与日期（邮箱、授权码、保存目录保留）" @click="onReset">
        恢复默认
      </el-button>
      <el-button type="primary" :loading="store.saving" @click="store.save">保存配置</el-button>
      <span v-if="store.dirty" class="dirty-hint">
        有未保存的修改
        <el-button link type="primary" @click="store.discard">放弃修改</el-button>
      </span>
    </div>
  </section>
</template>
