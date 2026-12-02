<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ApiError } from '../api/http'
import { bootstrap, login } from '../stores/session'

type Mode = 'login' | 'bootstrap'

const route = useRoute()
const router = useRouter()
const mode = ref<Mode>('login')
const submitting = ref(false)

const credentials = reactive({ username: '', password: '' })
const initForm = reactive({
  tenantName: '',
  adminUsername: '',
  adminPassword: '',
  adminDisplayName: '',
  timezone: 'Asia/Shanghai',
})

const title = computed(() => (mode.value === 'login' ? '登录管理端' : '初始化第一个租户'))
const hint = computed(() => (mode.value === 'login'
  ? '使用管理员分配的账号登录。首次部署时先初始化租户与管理员。'
  : '初始化接口只在租户表为空时可用，执行后该入口会返回冲突提示。'))

function errorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    return error.hint ? `${error.message}（${error.hint}）` : error.message
  }
  return '无法连接管理 API，请确认后端已启动'
}

async function submitLogin() {
  if (!credentials.username || !credentials.password) {
    ElMessage.warning('请填写用户名与密码')
    return
  }
  submitting.value = true
  try {
    await login(credentials.username.trim(), credentials.password)
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/workbench'
    await router.replace(redirect)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    submitting.value = false
  }
}

async function submitBootstrap() {
  if (!initForm.tenantName || !initForm.adminUsername || !initForm.adminPassword || !initForm.adminDisplayName) {
    ElMessage.warning('请填写完整的租户与管理员信息')
    return
  }
  submitting.value = true
  try {
    await bootstrap({ ...initForm, adminUsername: initForm.adminUsername.trim() })
    ElMessage.success('租户已初始化，请用该账号登录')
    credentials.username = initForm.adminUsername
    credentials.password = initForm.adminPassword
    mode.value = 'login'
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="login-page">
    <section class="login-panel">
      <header class="login-heading">
        <span class="brand-mark" aria-hidden="true"><i></i><i></i><i></i><i></i></span>
        <div>
          <h1>{{ title }}</h1>
          <p>{{ hint }}</p>
        </div>
      </header>

      <div class="mode-switch">
        <button type="button" :class="{ active: mode === 'login' }" @click="mode = 'login'">登录</button>
        <button type="button" :class="{ active: mode === 'bootstrap' }" @click="mode = 'bootstrap'">首次初始化</button>
      </div>

      <form v-if="mode === 'login'" class="login-form" @submit.prevent="submitLogin">
        <label>
          <span>用户名</span>
          <el-input v-model="credentials.username" autocomplete="username" placeholder="例如 admin" />
        </label>
        <label>
          <span>密码</span>
          <el-input v-model="credentials.password" type="password" show-password
                    autocomplete="current-password" placeholder="登录密码" />
        </label>
        <el-button type="primary" native-type="submit" :loading="submitting">登录</el-button>
      </form>

      <form v-else class="login-form" @submit.prevent="submitBootstrap">
        <label>
          <span>租户名称</span>
          <el-input v-model="initForm.tenantName" placeholder="例如 某某文化传媒" />
        </label>
        <label>
          <span>管理员用户名</span>
          <el-input v-model="initForm.adminUsername" placeholder="2～64 位字母、数字或 . _ @ -" />
        </label>
        <label>
          <span>管理员显示名</span>
          <el-input v-model="initForm.adminDisplayName" placeholder="例如 张三" />
        </label>
        <label>
          <span>管理员密码</span>
          <el-input v-model="initForm.adminPassword" type="password" show-password placeholder="至少 8 位" />
        </label>
        <label>
          <span>租户时区</span>
          <el-input v-model="initForm.timezone" placeholder="Asia/Shanghai" />
        </label>
        <el-button type="primary" native-type="submit" :loading="submitting">初始化租户</el-button>
      </form>
    </section>
  </div>
</template>
