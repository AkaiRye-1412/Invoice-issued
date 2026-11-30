import { computed, reactive, ref, watch } from 'vue'
import { defineStore } from 'pinia'
import { ElMessage } from 'element-plus'
import { ApiError, initToken } from '../api/client'
import { getConfig, saveConfig } from '../api/config'

/** 06 §2.2 授权码三状态。 */
type AuthState = 'A' | 'B' | 'C'

const PLACEHOLDER: Record<AuthState, string> = {
  A: '已保存，留空则不变',
  B: '填写 IMAP 授权码',
  C: '更换邮箱后必须重新填写'
}

const EMAIL_RE = /^[^@\s]+@[^@\s]+\.[^@\s]+$/
const MAX_ITEMS = 50
const MAX_KEYWORD = 50

/** 本机时区：起始日 00:00:00.000（评审 D3）。 */
export function startOfDay(date: Date): number {
  const d = new Date(date)
  d.setHours(0, 0, 0, 0)
  return d.getTime()
}

/** 本机时区：结束日 23:59:59.999，含结束日全天（评审 D3）。 */
export function endOfDay(date: Date): number {
  const d = new Date(date)
  d.setHours(23, 59, 59, 999)
  return d.getTime()
}

/** 逗号/顿号/分号/换行都当分隔符——用户从 Excel 里粘过来通常是换行或逗号。 */
export function splitList(text: string): string[] {
  return text
    .split(/[,，;；\n\r]/)
    .map((item) => item.trim())
    .filter((item) => item.length > 0)
}

export const useConfigStore = defineStore('config', () => {
  const form = reactive({
    mailAccount: '',
    authCode: '',
    sendersText: '',
    keywordsText: '',
    dateFrom: null as number | null,
    dateTo: null as number | null,
    saveDir: ''
  })

  const hasAuthCode = ref(false)
  const savedMail = ref('')
  const baseline = ref('')
  const loading = ref(false)
  const saving = ref(false)
  const loadError = ref('')
  const errors = reactive<Record<string, string>>({})
  let started = false

  const isDesktop = computed(() => typeof window.desktop?.pickFolder === 'function')

  const authState = computed<AuthState>(() => {
    if (!hasAuthCode.value) return 'B'
    return normalizeMail(form.mailAccount) === savedMail.value ? 'A' : 'C'
  })

  const authPlaceholder = computed(() => PLACEHOLDER[authState.value])

  /** 状态 C 的红色提示要"改完邮箱立刻出现"，不能等保存（06 §2.2 提醒 2）。 */
  const authHint = computed(() => {
    if (errors.authCode) return errors.authCode
    return authState.value === 'C' && form.authCode.trim() === '' ? '更换邮箱后必须重新填写授权码' : ''
  })

  const dirty = computed(() => form.authCode !== '' || snapshot() !== baseline.value)

  function normalizeMail(mail: string): string {
    return mail.trim().toLowerCase()
  }

  function snapshot(): string {
    return JSON.stringify({
      mailAccount: normalizeMail(form.mailAccount),
      senders: splitList(form.sendersText),
      keywords: splitList(form.keywordsText),
      dateFrom: form.dateFrom,
      dateTo: form.dateTo,
      saveDir: form.saveDir.trim()
    })
  }

  // 用户一动手就撤掉上一轮的红色提示，避免"改完还红着"
  watch(form, () => {
    for (const key of Object.keys(errors)) delete errors[key]
  })

  function validate(): string {
    for (const key of Object.keys(errors)) delete errors[key]

    const mail = form.mailAccount.trim()
    if (!mail) {
      errors.mailAccount = '请填写邮箱地址'
      return errors.mailAccount
    }
    if (!EMAIL_RE.test(mail) || mail.length > 255) {
      errors.mailAccount = '邮箱地址格式不正确'
      return errors.mailAccount
    }

    if (form.authCode.trim() === '') {
      if (authState.value === 'B') {
        errors.authCode = '请填写授权码'
        return errors.authCode
      }
      if (authState.value === 'C') {
        errors.authCode = '更换邮箱后必须重新填写授权码'
        return errors.authCode
      }
    } else if (form.authCode.length > 255) {
      errors.authCode = '授权码长度不能超过 255'
      return errors.authCode
    }

    const senders = splitList(form.sendersText)
    if (senders.length > MAX_ITEMS) {
      errors.sendersText = '发件人最多 50 个'
      return errors.sendersText
    }
    const badSender = senders.find((item) => !EMAIL_RE.test(item))
    if (badSender) {
      errors.sendersText = `发件人「${badSender}」格式不正确`
      return errors.sendersText
    }

    const keywords = splitList(form.keywordsText)
    if (keywords.length > MAX_ITEMS) {
      errors.keywordsText = '关键词最多 50 个'
      return errors.keywordsText
    }
    const longKeyword = keywords.find((item) => item.length > MAX_KEYWORD)
    if (longKeyword) {
      errors.keywordsText = `关键词「${longKeyword}」长度不能超过 50`
      return errors.keywordsText
    }

    if (form.dateFrom !== null && form.dateTo !== null && form.dateFrom > form.dateTo) {
      errors.dateTo = '起始日期不能晚于结束日期'
      return errors.dateTo
    }

    if (!form.saveDir.trim()) {
      errors.saveDir = '请选择保存目录'
      return errors.saveDir
    }

    return ''
  }

  async function load(): Promise<void> {
    loading.value = true
    loadError.value = ''
    try {
      const data = await getConfig()
      form.mailAccount = data.mailAccount
      form.authCode = ''
      form.sendersText = data.senders.join(', ')
      form.keywordsText = data.keywords.join(', ')
      form.dateFrom = data.dateFrom
      form.dateTo = data.dateTo
      form.saveDir = data.saveDir
      hasAuthCode.value = data.hasAuthCode
      savedMail.value = normalizeMail(data.mailAccount)
      baseline.value = snapshot()
    } catch (error) {
      loadError.value = error instanceof ApiError ? error.message : '读取配置失败，请重试'
    } finally {
      loading.value = false
    }
  }

  async function init(): Promise<void> {
    if (started) return
    started = true
    await initToken()
    await load()
  }

  async function save(): Promise<boolean> {
    const message = validate()
    if (message) {
      ElMessage.error(message)
      return false
    }
    saving.value = true
    try {
      const authCode = form.authCode.trim()
      await saveConfig({
        mailAccount: form.mailAccount.trim(),
        authCode,
        senders: splitList(form.sendersText),
        keywords: splitList(form.keywordsText),
        dateFrom: form.dateFrom,
        dateTo: form.dateTo,
        saveDir: form.saveDir.trim()
      })

      // 保存成功后清空授权码框，回到状态 A（06 §2.2 提醒 1）
      hasAuthCode.value = hasAuthCode.value || authCode !== ''
      savedMail.value = normalizeMail(form.mailAccount)
      form.authCode = ''
      baseline.value = snapshot()
      ElMessage.success('配置已保存')
      return true
    } catch (error) {
      handleSaveError(error)
      return false
    } finally {
      saving.value = false
    }
  }

  function handleSaveError(error: unknown): void {
    if (!(error instanceof ApiError)) {
      ElMessage.error('保存失败，请稍后重试')
      return
    }
    switch (error.code) {
      case 5001:
        errors.saveDir = error.message
        break
      case 1001:
        if (error.message.includes('授权码')) {
          errors.authCode = error.message
        } else if (error.message.includes('邮箱')) {
          errors.mailAccount = error.message
        } else if (error.message.includes('发件人')) {
          errors.sendersText = error.message
        } else if (error.message.includes('关键词')) {
          errors.keywordsText = error.message
        } else if (error.message.includes('日期')) {
          errors.dateTo = error.message
        }
        break
      default:
        break
    }
    ElMessage.error(error.message)
  }

  /** 恢复默认 = 清空筛选条件（邮箱/授权码/保存目录保留，避免误点丢账号）。 */
  function resetFilters(): void {
    form.sendersText = ''
    form.keywordsText = ''
    form.dateFrom = null
    form.dateTo = null
  }

  /** 放弃未保存修改：直接从服务端重读，避免手算基线出错。 */
  async function discard(): Promise<void> {
    await load()
  }

  /**
   * 打开系统目录选择框。
   *
   * @return 是否真的弹出了系统对话框；false 表示当前环境（浏览器预览）没有这个能力，
   *         调用方应把焦点交给输入框让用户手填——静默 return 会让人以为按钮是坏的。
   */
  async function pickFolder(): Promise<boolean> {
    const bridge = window.desktop
    if (!bridge?.pickFolder) {
      ElMessage.info('浏览器预览无法弹出系统选择框，请直接粘贴完整路径；用桌面程序启动时此按钮可用')
      return false
    }
    const picked = await bridge.pickFolder()
    if (!picked) return true
    const changed = picked !== form.saveDir
    form.saveDir = picked
    if (changed) {
      // 06 X4：去重按保存目录隔离，改目录必然重下一份，必须提示
      ElMessage.warning(`保存目录已设置为 ${picked}（新目录下已抓过的附件会重新下载一次）`)
    }
    return true
  }

  return {
    form,
    hasAuthCode,
    loading,
    saving,
    loadError,
    errors,
    isDesktop,
    authState,
    authPlaceholder,
    authHint,
    dirty,
    init,
    load,
    validate,
    save,
    resetFilters,
    discard,
    pickFolder
  }
})
