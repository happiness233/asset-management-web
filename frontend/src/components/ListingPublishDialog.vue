<script setup lang="ts">
/**
 * 资产发布/编辑弹窗（可复用）
 * - 后台管理页与「企业用户-我发布的资产」共用
 * - requireReview = true 时（企业发布），提交后进入「待审核」，前台不可见
 * - 图片上传到服务端
 */
import { ref, computed, watch } from 'vue'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import {
  saveListing, CATEGORY_LABELS, buildRegionPath, regionEnumOfCity,
  type ListingVO, type PublishType, type AssetCategory, type Region
} from '@/api'
import FileUpload from '@/components/FileUpload.vue'
import RegionCascader from '@/components/RegionCascader.vue'

const props = withDefaults(
  defineProps<{
    modelValue: boolean
    /** 传入则为编辑，不传为新增 */
    listing?: ListingVO | null
    /** 发布方账号ID：企业用户发布时绑定自己，便于「我发布的资产」归属 */
    ownerAccountId?: number
    /**
     * 是否需要平台审核
     * true  → 企业发布，提交后为「待审核」，通过后才上架
     * false → 平台运营发布，直接生效
     */
    requireReview?: boolean
    /** 锁定发布形式：从「法拍场次与报名」新建时固定为 FORECLOSURE */
    fixedPublishType?: PublishType
    /** 隐藏「法拍」选项：资产与发布只负责出售 / 招商 */
    excludeForeclosure?: boolean
  }>(),
  { listing: null, requireReview: false }
)

const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'saved'): void
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

const saving = ref(false)
const formRef = ref<FormInstance>()
const isEdit = computed(() => !!props.listing)

/** 内置示意图（方便快速填充，也可自行上传） */
const IMAGE_OPTIONS = [
  { label: '住宅', value: '/img/house-1.svg' },
  { label: '住宅（备选）', value: '/img/house-2.svg' },
  { label: '商铺', value: '/img/shop-1.svg' },
  { label: '商铺（备选）', value: '/img/shop-2.svg' },
  { label: '写字楼', value: '/img/office-1.svg' },
  { label: '厂房', value: '/img/factory-1.svg' },
  { label: '土地', value: '/img/land-1.svg' },
  { label: '法拍', value: '/img/court-1.svg' }
]

/** 资产图片（可上传多张） */
const imageList = ref<string[]>([])
/** 权属证明材料（房产证 / 土地证 / 法院裁定书 / 授权书，可多份） */
const docList = ref<string[]>([])

/**
 * 地区选择变化
 * 同时维护三级代码与旧版枚举，保证新旧逻辑都能用
 */
function onRegionChange(v: { province?: string; city?: string; district?: string }) {
  form.value.provinceCode = v.province
  form.value.cityCode = v.city
  form.value.districtCode = v.district
  form.value.region = regionEnumOfCity(v.city)
}

/** 追加一份示例材料 */
function addCertDoc(path: string) {
  docList.value = [path, ...docList.value]
}

function emptyForm() {
  return {
    id: undefined as number | undefined,
    assetCode: '',
    title: '',
    summary: '',
    publishType: 'SALE' as PublishType,
    category: 'RESIDENTIAL' as AssetCategory,
    /** 旧版单级枚举（由城市代码推导，保留兼容） */
    region: 'HANGZHOU' as Region,
    /** 三级行政区划代码 */
    provinceCode: '330000' as string | undefined,
    cityCode: '330100' as string | undefined,
    districtCode: '330106' as string | undefined,
    address: '',
    area: 0,
    floorInfo: '',
    yearBuilt: undefined as number | undefined,
    orientation: '',
    structure: '',
    ownerName: '',
    coverUrl: '/img/house-1.svg',
    images: ['/img/house-1.svg'],
    ownershipDocs: [] as string[],
    description: '',
    price: undefined as number | undefined,
    priceUnit: '万元',
    negotiable: false,
    rentPrice: undefined as number | undefined,
    rentUnit: '元/㎡/月',
    leaseTerm: '',
    investCondition: '',
    startPrice: undefined as number | undefined,
    deposit: undefined as number | undefined,
    signupStart: '',
    signupEnd: '',
    auctionTime: '',
    courtName: '',
    caseNo: '',
    entrustNo: '',
    announcementSource: '',
    status: 'DRAFT' as 'PUBLISHED' | 'DRAFT' | 'CLOSED' | 'OFFLINE'
  }
}

const form = ref(emptyForm())

const isForeclosure = computed(() => form.value.publishType === 'FORECLOSURE')
/** 企业发布（requireReview）不具备法拍发布主体资格，自动隐藏该选项 */
const hideForeclosureOption = computed(() => props.excludeForeclosure || props.requireReview)
const required = (msg: string) => [{ required: true, message: msg, trigger: 'blur' as const }]
/** 三类业务字段/校验分离：法拍不需要面积楼层朝向，但必须有法院要素与时间窗 */
const rules = computed<FormRules>(() => ({
  title: required('请输入发布标题'),
  assetCode: required('请输入资产编号'),
  address: required('请输入详细地址'),
  area: isForeclosure.value ? [] : required('请输入建筑面积'),
  startPrice: isForeclosure.value ? required('请输入起拍价') : [],
  deposit: isForeclosure.value ? required('请输入保证金') : [],
  signupStart: isForeclosure.value ? required('请选择报名开始时间') : [],
  signupEnd: isForeclosure.value ? required('请选择报名截止时间') : [],
  auctionTime: isForeclosure.value ? required('请选择开拍时间') : [],
  courtName: isForeclosure.value ? required('请输入处置法院') : [],
  caseNo: isForeclosure.value ? required('请输入案号') : []
}))

/** 切换发布形式时清空其它类型的条款，避免法拍记录带租金单位等脏数据 */
function onPublishTypeChange() {
  const f = form.value
  if (f.publishType === 'FORECLOSURE') {
    f.price = undefined; f.priceUnit = '万元'; f.negotiable = false
    f.rentPrice = undefined; f.rentUnit = '元/㎡/月'; f.leaseTerm = ''; f.investCondition = ''
  } else if (f.publishType === 'INVEST') {
    f.price = undefined; f.negotiable = false
    f.startPrice = undefined; f.deposit = undefined; f.signupStart = ''
    f.signupEnd = ''; f.auctionTime = ''; f.courtName = ''; f.caseNo = ''
  } else {
    f.rentPrice = undefined; f.leaseTerm = ''; f.investCondition = ''
    f.startPrice = undefined; f.deposit = undefined; f.signupStart = ''
    f.signupEnd = ''; f.auctionTime = ''; f.courtName = ''; f.caseNo = ''
  }
}

/** 打开时初始化表单 */
watch(
  () => props.modelValue,
  (open) => {
    if (!open) return
    if (props.listing) {
      const row = props.listing
      form.value = {
        id: row.id,
        assetCode: row.asset.assetCode,
        title: row.title,
        summary: row.summary || '',
        publishType: row.publishType,
        category: row.asset.category,
        region: row.asset.region,
        provinceCode: row.asset.provinceCode,
        cityCode: row.asset.cityCode,
        districtCode: row.asset.districtCode,
        address: row.asset.address,
        area: row.asset.area,
        floorInfo: row.asset.floorInfo || '',
        yearBuilt: row.asset.yearBuilt,
        orientation: row.asset.orientation || '',
        structure: row.asset.structure || '',
        ownerName: row.asset.ownerName || '',
        coverUrl: row.asset.coverUrl,
        images: row.asset.images.slice(),
        ownershipDocs: (row.asset.ownershipDocs || []).slice(),
        description: row.asset.description,
        price: row.price,
        priceUnit: row.priceUnit || '万元',
        negotiable: !!row.negotiable,
        rentPrice: row.rentPrice,
        rentUnit: row.rentUnit || '元/㎡/月',
        leaseTerm: row.leaseTerm || '',
        investCondition: row.investCondition || '',
        startPrice: row.startPrice,
        deposit: row.deposit,
        signupStart: row.signupStart || '',
        signupEnd: row.signupEnd || '',
        auctionTime: row.auctionTime || '',
        courtName: row.courtName || '',
        caseNo: row.caseNo || '',
        entrustNo: row.entrustNo || '',
        announcementSource: row.announcementSource || '',
        status: row.status === 'PUBLISHED' ? 'PUBLISHED'
          : row.status === 'CLOSED' ? 'CLOSED'
            : row.status === 'OFFLINE' ? 'OFFLINE' : 'DRAFT'
      }
    } else {
      const f = emptyForm()
      if (props.fixedPublishType) f.publishType = props.fixedPublishType
      f.assetCode = `ZC${new Date().getFullYear()}${String(Math.floor(Math.random() * 900) + 100)}`
      // 企业发布的主操作是「提交审核」，默认选中它而不是草稿
      if (props.requireReview) f.status = 'PUBLISHED'
      // 法拍场次由平台辅助机构依据法院委托发布，主操作是「依法公告」而不是先存草稿
      if (props.fixedPublishType === 'FORECLOSURE') f.status = 'PUBLISHED'
      form.value = f
    }
    // 图片列表与表单同步（上传组件独立维护）
    imageList.value = form.value.images.slice()
    docList.value = (form.value.ownershipDocs || []).slice()
  }
)

/**
 * 状态可选项
 *   · 资产：草稿 / 已发布 / 已关闭 / 已下架
 *   · 法拍：用公告口径（暂存 / 依法公告 / 已结案 / 公告撤回），与资产区分，
 *     避免把司法拍卖说成"商品上架"。默认选「依法公告」。
 */
const statusOptions = computed(() => {
  if (isForeclosure.value) {
    return [
      { label: '暂存（未发布公告）', value: 'DRAFT' },
      { label: '已公告（前台可见）', value: 'PUBLISHED' },
      { label: '已结案（不再接受报名）', value: 'CLOSED' },
      { label: '公告已撤回', value: 'OFFLINE' }
    ]
  }
  return props.requireReview
    ? [
        { label: '保存为草稿（不提交审核）', value: 'DRAFT' },
        { label: '提交审核（通过后前台可见）', value: 'PUBLISHED' },
        { label: '已关闭', value: 'CLOSED' },
        { label: '保持已下架', value: 'OFFLINE' }
      ]
    : [
        { label: '草稿（前台不可见）', value: 'DRAFT' },
        { label: '已发布（前台可见）', value: 'PUBLISHED' },
        { label: '已关闭', value: 'CLOSED' },
        { label: '保持已下架', value: 'OFFLINE' }
      ]
})

async function onSubmit() {
  if (!formRef.value) return
  await formRef.value.validate(async (valid) => {
    if (!valid) return
    saving.value = true
    try {
      const f = form.value
      // 企业发布需要平台审核 → 必须提供权属证明材料，否则审核无依据
      if (props.requireReview && f.publishType === 'FORECLOSURE') {
        saving.value = false
        ElMessage.error('法拍信息只能由平台依据法院委托发布，入驻企业不可发布')
        return
      }
      if (f.publishType === 'FORECLOSURE') {
        const t = (x: string) => new Date((x || '').replace(/-/g, '/')).getTime()
        if (!f.signupStart || !f.signupEnd || !f.auctionTime ||
            !(t(f.signupStart) < t(f.signupEnd) && t(f.signupEnd) <= t(f.auctionTime))) {
          saving.value = false
          ElMessage.warning('法拍时间窗不合法：报名开始 < 报名截止 ≤ 开拍时间')
          return
        }
        if (!(f.startPrice! > 0 && f.deposit! > 0 && f.deposit! < f.startPrice!)) {
          saving.value = false
          ElMessage.warning('保证金须大于 0 且小于起拍价')
          return
        }
        if (!docList.value.length) {
          saving.value = false
          ElMessage.warning('法拍必须上传法院公告 / 执行裁定书等处置依据')
          return
        }
      }
      if (props.requireReview && !docList.value.length) {
        saving.value = false
        ElMessage.warning('请上传权属证明材料（房产证 / 土地证 / 法院裁定书 / 授权书）')
        return
      }
      const images = imageList.value.length ? imageList.value : f.images
      const res = await saveListing({
        id: f.id,
        ownerAccountId: props.ownerAccountId,
        publishType: f.publishType,
        title: f.title,
        summary: f.summary || undefined,
        // 只写当前发布形式的条款；其它类型字段显式置空，避免编辑切换时残留
        ...(f.publishType === 'FORECLOSURE'
          ? {
              price: undefined, priceUnit: undefined, negotiable: undefined,
              rentPrice: undefined, rentUnit: undefined, leaseTerm: undefined, investCondition: undefined,
              startPrice: f.startPrice, deposit: f.deposit,
              signupStart: f.signupStart, signupEnd: f.signupEnd,
              auctionTime: f.auctionTime, courtName: f.courtName, caseNo: f.caseNo,
              entrustNo: f.entrustNo || undefined, announcementSource: f.announcementSource || undefined
            }
          : f.publishType === 'INVEST'
            ? {
                price: undefined, priceUnit: undefined, negotiable: undefined,
                rentPrice: f.rentPrice, rentUnit: f.rentUnit,
                leaseTerm: f.leaseTerm || undefined, investCondition: f.investCondition || undefined,
                startPrice: undefined, deposit: undefined, signupStart: undefined,
                signupEnd: undefined, auctionTime: undefined, courtName: undefined, caseNo: undefined,
                entrustNo: undefined, announcementSource: undefined
              }
            : {
                price: f.price, priceUnit: f.priceUnit, negotiable: f.negotiable,
                rentPrice: undefined, rentUnit: undefined, leaseTerm: undefined, investCondition: undefined,
                startPrice: undefined, deposit: undefined, signupStart: undefined,
                signupEnd: undefined, auctionTime: undefined, courtName: undefined, caseNo: undefined,
                entrustNo: undefined, announcementSource: undefined
              }),
        status: f.status,
        asset: {
          id: f.id ?? 0,
          assetCode: f.assetCode,
          name: f.title,
          category: f.category,
          region: f.region,
          provinceCode: f.provinceCode,
          cityCode: f.cityCode,
          districtCode: f.districtCode,
          regionPath: buildRegionPath(f.provinceCode, f.cityCode, f.districtCode),
          address: f.address,
          area: f.area,
          floorInfo: f.floorInfo || undefined,
          yearBuilt: f.yearBuilt,
          orientation: f.orientation || undefined,
          structure: f.structure || undefined,
          ownerName: f.ownerName || undefined,
          coverUrl: images[0] || f.coverUrl,
          images,
          ownershipDocs: docList.value.slice(),
          description: f.description,
          status: 'ONLINE'
        }
      })
      // 按实际结果给出准确提示（企业提交后是待审核，不是直接上架）
      if (res.status === 'PENDING_REVIEW') {
        ElMessage.success('已提交审核，通过后将自动上架（可在「我发布的资产」查看进度）')
      } else if (res.status === 'PUBLISHED') {
        ElMessage.success(isEdit.value ? '保存成功，已上架' : `发布成功（编号 ${res.asset.assetCode}）`)
      } else {
        ElMessage.success(isEdit.value ? '保存成功' : `保存成功（编号 ${res.asset.assetCode}）`)
      }
      visible.value = false
      emit('saved')
    } finally {
      saving.value = false
    }
  })
}
</script>

<template>
  <el-dialog
    v-model="visible"
:title="fixedPublishType === 'FORECLOSURE' ? (isEdit ? '编辑法拍场次' : '新建法拍场次') : (isEdit ? '编辑资产与发布' : '发布新资产')"
    width="860px"
    top="5vh"
  >
    <el-form ref="formRef" :model="form" :rules="rules" label-width="100px" class="edit-form">
      <el-alert
        v-if="hideForeclosureOption && form.publishType === 'FORECLOSURE'"
        type="info"
        :closable="false"
        show-icon
        :title="requireReview
          ? '该企业账号不具备法拍发布主体资格；历史法拍记录只能下架或由平台辅助机构接管。'
          : '该记录为法拍标的，条款与场次请到「法拍场次与报名」维护。'"
        class="entry-tip"
      />
      <el-alert
        v-if="fixedPublishType === 'FORECLOSURE'"
        type="info"
        :closable="false"
        show-icon
        title="请依据法院公告与委托材料填写。"
        class="entry-tip"
      />
      <el-divider content-position="left">基础信息</el-divider>
      <el-row :gutter="16">
        <el-col :span="12">
          <el-form-item label="资产编号" prop="assetCode">
            <el-input v-model="form.assetCode" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item v-if="!fixedPublishType" label="发布形式">
            <el-radio-group v-model="form.publishType" @change="onPublishTypeChange">
              <el-radio-button value="SALE">出售</el-radio-button>
              <el-radio-button value="INVEST">招商</el-radio-button>
              <el-radio-button v-if="!hideForeclosureOption" value="FORECLOSURE">法拍</el-radio-button>
            </el-radio-group>
          </el-form-item>
        </el-col>
      </el-row>

      <el-form-item label="发布标题" prop="title">
        <el-input v-model="form.title" placeholder="例如：杭州市西湖区某小区 128㎡ 住宅出售" />
      </el-form-item>

      <el-form-item label="一句话卖点">
        <el-input
          v-model="form.summary"
          :placeholder="isForeclosure ? '例如：法院处置 · 一拍 · 按现状拍卖' : '例如：地铁口 · 南北通透 · 产权清晰'"
        />
      </el-form-item>

      <el-row :gutter="16">
        <el-col :span="12">
          <el-form-item label="资产类型">
            <el-select v-model="form.category" style="width: 100%">
              <el-option v-for="(label, code) in CATEGORY_LABELS" :key="code" :label="label" :value="code" />
            </el-select>
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item :label="isForeclosure ? '公告状态' : '发布状态'">
            <el-select v-model="form.status" style="width: 100%">
              <el-option v-for="o in statusOptions" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
          </el-form-item>
        </el-col>
      </el-row>

      <!-- 所在地区单独占一行：三级路径较长，挤在 1/3 列里会被截断 -->
      <el-form-item label="所在地区" prop="provinceCode">
        <RegionCascader
          :model-value="{
            province: form.provinceCode,
            city: form.cityCode,
            district: form.districtCode
          }"
          depth="district"
          @change="onRegionChange"
        />
        <div class="region-hint">按「省 / 市 / 区县」三级选择，市级以下可只选到市</div>
      </el-form-item>

      <el-divider content-position="left">资产参数</el-divider>
      <el-form-item label="详细地址" prop="address">
        <el-input v-model="form.address" />
      </el-form-item>
      <el-row v-if="!isForeclosure" :gutter="16">
        <el-col :span="8">
          <el-form-item label="建筑面积" prop="area">
            <el-input-number v-model="form.area" :min="0" :precision="2" :controls="false" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="8">
          <el-form-item label="楼层">
            <el-input v-model="form.floorInfo" placeholder="如 12/18层" />
          </el-form-item>
        </el-col>
        <el-col :span="8">
          <el-form-item label="建成年份">
            <el-input-number v-model="form.yearBuilt" :min="1900" :max="2100" :controls="false" style="width: 100%" />
          </el-form-item>
        </el-col>
      </el-row>
      <el-row v-if="!isForeclosure" :gutter="16">
        <el-col :span="8">
          <el-form-item label="朝向">
            <el-input v-model="form.orientation" placeholder="如 南" />
          </el-form-item>
        </el-col>
        <el-col :span="8">
          <el-form-item label="建筑结构">
            <el-input v-model="form.structure" placeholder="如 框架" />
          </el-form-item>
        </el-col>
        <el-col :span="8">
          <el-form-item label="权属人">
            <el-input v-model="form.ownerName" />
          </el-form-item>
        </el-col>
      </el-row>

      <el-form-item label="资产图片">
        <div class="image-block">
          <FileUpload
            v-model="imageList"
            multiple
            biz-type="ASSET_IMAGE"
            :accept="['jpg', 'jpeg', 'png', 'webp']"
            :max-size-mb="5"
            button-text="上传资产图片"
            tip="第一张自动作为封面；支持 JPG / PNG，单张不超过 5MB"
          />
          <div class="quick-images">
            <span class="quick-label">或用示意图快速填充：</span>
            <el-button
              v-for="o in IMAGE_OPTIONS"
              :key="o.value"
              size="small"
              @click="imageList = [o.value, ...imageList]"
            >{{ o.label }}</el-button>
          </div>
        </div>
      </el-form-item>

      <el-form-item label="权属证明材料">
        <div class="image-block">
          <FileUpload
            v-model="docList"
            multiple
            biz-type="OTHER"
            :accept="['jpg', 'jpeg', 'png', 'webp', 'pdf']"
            :max-size-mb="10"
            button-text="上传权属证明材料"
            :tip="requireReview
              ? '企业发布必传：房产证 / 土地证 / 法院裁定书 / 授权委托书，作为平台审核依据'
              : '选填：便于后续核验（房产证 / 土地证 / 法院裁定书）'"
          />
          <div class="quick-images">
            <span class="quick-label">或用示意图填充：</span>
            <el-button size="small" @click="addCertDoc('/img/cert-title.svg')">房产证</el-button>
            <el-button size="small" @click="addCertDoc('/img/cert-court.svg')">法院裁定书</el-button>
          </div>
        </div>
      </el-form-item>

      <el-alert
        v-if="requireReview && form.status === 'PUBLISHED'"
        type="warning"
        :closable="false"
        show-icon
        class="review-hint"
        title="提交后将进入平台审核，通过后才会在前台展示"
      >
        <template #default>
          企业自主发布的资产需平台核验权属材料与信息真实性，通常 1 个工作日内完成审核。
          审核未通过会退回并说明原因，可修改后重新提交。
        </template>
      </el-alert>

      <el-form-item label="资产描述">
        <el-input v-model="form.description" type="textarea" :rows="4" />
      </el-form-item>

      <el-divider content-position="left">
        {{ form.publishType === 'SALE' ? '出售价格' : form.publishType === 'INVEST' ? '招商条款' : '法拍信息' }}
      </el-divider>

      <template v-if="form.publishType === 'SALE'">
        <el-row :gutter="16">
          <el-col :span="8">
            <el-form-item label="售价">
              <el-input-number v-model="form.price" :min="0" :precision="2" :controls="false" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="价格单位">
              <el-input v-model="form.priceUnit" />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="价格面议">
              <el-switch v-model="form.negotiable" />
            </el-form-item>
          </el-col>
        </el-row>
      </template>

      <template v-else-if="form.publishType === 'INVEST'">
        <el-row :gutter="16">
          <el-col :span="8">
            <el-form-item label="租金">
              <el-input-number v-model="form.rentPrice" :min="0" :precision="2" :controls="false" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="租金单位">
              <el-input v-model="form.rentUnit" />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="租期要求">
              <el-input v-model="form.leaseTerm" placeholder="如 3 年起租" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="招商条件">
          <el-input v-model="form.investCondition" type="textarea" :rows="2" placeholder="押付方式、免租期、优惠政策等" />
        </el-form-item>
      </template>

      <template v-else>
        <el-row :gutter="16">
          <el-col :span="8">
            <el-form-item label="起拍价" prop="startPrice">
              <el-input-number v-model="form.startPrice" :min="0" :precision="2" :controls="false" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="保证金" prop="deposit">
              <el-input-number v-model="form.deposit" :min="0" :precision="2" :controls="false" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="处置法院" prop="courtName">
              <el-input v-model="form.courtName" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="16">
          <el-col :span="8">
            <el-form-item label="报名开始" prop="signupStart">
              <el-date-picker
                v-model="form.signupStart"
                type="datetime"
                value-format="YYYY-MM-DD HH:mm:ss"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="报名截止" prop="signupEnd">
              <el-date-picker
                v-model="form.signupEnd"
                type="datetime"
                value-format="YYYY-MM-DD HH:mm:ss"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="开拍时间" prop="auctionTime">
              <el-date-picker
                v-model="form.auctionTime"
                type="datetime"
                value-format="YYYY-MM-DD HH:mm:ss"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="案号" prop="caseNo">
          <el-input v-model="form.caseNo" placeholder="如 (2026)苏0106执恢128号" />
        </el-form-item>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="委托编号">
              <el-input v-model="form.entrustNo" placeholder="法院 / 处置机构委托批次编号" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="公告来源">
              <el-input v-model="form.announcementSource" placeholder="如：人民法院诉讼资产网 / 法院公告" />
            </el-form-item>
          </el-col>
        </el-row>
      </template>
    </el-form>

    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="onSubmit">保存</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.edit-form {
  max-height: 62vh;
  overflow-y: auto;
  padding-right: 10px;
}

.cover-preview {
  width: 120px;
  height: 84px;
  object-fit: cover;
  border-radius: var(--ap-radius);
  border: 1px solid var(--ap-border);
  margin-left: 12px;
  vertical-align: middle;
}

.upload-hint {
  font-size: 12px;
  color: #9ca3af;
  margin-top: 4px;
}

.image-block {
  width: 100%;
}

.quick-images {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  margin-top: 10px;
}

.quick-label {
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.region-hint {
  margin-top: 4px;
  font-size: 12px;
  color: #9ca3af;
}

.review-hint {
  margin: 0 0 16px;
  align-items: flex-start;
}

.review-hint :deep(.el-alert__content) {
  line-height: 1.8;
}
</style>
