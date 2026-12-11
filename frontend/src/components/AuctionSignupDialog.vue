<script setup lang="ts">
/**
 * 法拍报名弹窗（共用）
 *
 * 为什么抽出来：法拍专区与标的详情页都要能报名。此前详情页的「报名参拍」
 * 先跳到 /foreclosure 再弹窗，用户会觉得"点了报名却换了个页面"。
 * 现在两个入口共用同一个弹窗组件，在哪个页面点就在哪个页面弹。
 */
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { submitAuctionSignup, type AuctionSessionView } from '@/api'
import { useUserStore } from '@/stores/user'

const props = defineProps<{
  modelValue: boolean
  session: AuctionSessionView | null
}>()
const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'submitted', signupNo: string): void
}>()

const userStore = useUserStore()
const router = useRouter()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

const submitting = ref(false)
const submitted = ref(false)
const submittedNo = ref('')
const formRef = ref<FormInstance>()
const agree = ref(false)

const form = ref({
  realName: '',
  phone: '',
  idCard: '',
  company: '',
  remark: ''
})

const rules: FormRules = {
  realName: [{ required: true, message: '请填写真实姓名', trigger: 'blur' }],
  phone: [
    { required: true, message: '请填写联系电话', trigger: 'blur' },
    { pattern: /^1[3-9]\d{9}$/, message: '手机号格式不正确', trigger: 'blur' }
  ],
  idCard: [
    { required: true, message: '请填写证件号码', trigger: 'blur' },
    { pattern: /^\d{17}[\dXx]$/, message: '身份证号格式不正确', trigger: 'blur' }
  ]
}

// 每次打开都重置：避免上一次的报名编号、勾选状态残留
watch(
  () => props.modelValue,
  (open) => {
    if (!open) return
    submitted.value = false
    submittedNo.value = ''
    agree.value = false
    formRef.value?.clearValidate()
    form.value = {
      realName: userStore.user?.realName || '',
      phone: userStore.user?.phone || '',
      idCard: '',
      company: '',
      remark: ''
    }
  }
)

async function onSubmit() {
  if (!formRef.value || !props.session) return
  if (!agree.value) {
    ElMessage.warning('请先阅读并同意竞买风险提示')
    return
  }
  await formRef.value.validate(async (valid) => {
    if (!valid) return
    submitting.value = true
    try {
      const res = await submitAuctionSignup({
        sessionId: props.session!.id,
        realName: form.value.realName,
        phone: form.value.phone,
        idCard: form.value.idCard,
        company: form.value.company || undefined,
        remark: form.value.remark || undefined,
        userId: userStore.user?.id
      })
      submittedNo.value = res.signupNo
      submitted.value = true
      ElMessage.success('报名已提交，等待运营审核')
      emit('submitted', res.signupNo)
    } catch (e) {
      ElMessage.error((e as Error).message || '报名失败')
    } finally {
      submitting.value = false
    }
  })
}
</script>

<template>
  <el-dialog v-model="visible" title="报名参拍" width="580px" destroy-on-close align-center class="ap-modal">
    <template v-if="submitted">
      <el-result icon="success" title="报名已提交" :sub-title="`报名编号：${submittedNo}`">
        <template #extra>
          <p class="result-tip">
            运营人员将在 1 个工作日内与你联系，核验竞买资格并告知保证金缴纳方式。<br />
            请在报名截止前完成保证金缴纳，逾期视为放弃。
          </p>
          <el-button type="primary" @click="visible = false">知道了</el-button>
          <el-button @click="visible = false; router.push('/my/auction-signups')">查看我的报名</el-button>
        </template>
      </el-result>
    </template>

    <template v-else>
      <el-alert type="error" :closable="false" show-icon class="signup-alert">
        <template #title>{{ session?.title }}</template>
        <template #default>
          起拍价 {{ session?.startPrice }} 万元，保证金 {{ session?.deposit }} 万元，
          报名截止 {{ session?.signupEnd }}
        </template>
      </el-alert>

      <el-form ref="formRef" :model="form" :rules="rules" label-width="90px" class="signup-form">
        <el-form-item label="真实姓名" prop="realName">
          <el-input v-model="form.realName" placeholder="须与证件一致" />
        </el-form-item>
        <el-form-item label="联系电话" prop="phone">
          <el-input v-model="form.phone" placeholder="请输入手机号" maxlength="11" />
        </el-form-item>
        <el-form-item label="证件号码" prop="idCard">
          <el-input v-model="form.idCard" placeholder="身份证号（仅用于资格核验）" maxlength="18" />
        </el-form-item>
        <el-form-item label="单位名称">
          <el-input v-model="form.company" placeholder="个人参拍可不填" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="form.remark" type="textarea" :rows="2" placeholder="如需代理参拍请说明" />
        </el-form-item>
        <el-form-item>
          <el-checkbox v-model="agree">
            我已阅读并理解竞买风险提示，接受标的物按现状拍卖
          </el-checkbox>
        </el-form-item>
      </el-form>
    </template>

    <template v-if="!submitted" #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="danger" :loading="submitting" @click="onSubmit">提交报名</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.signup-alert {
  margin-bottom: 14px;
}

.signup-form {
  margin-top: 4px;
}

.result-tip {
  font-size: 13px;
  color: var(--ap-text-secondary);
  line-height: 1.7;
  margin: 0 0 12px;
}
</style>
