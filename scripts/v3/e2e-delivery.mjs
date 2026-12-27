#!/usr/bin/env node
// V3-06 交付演示：普通账号真实浏览器全链（Playwright Chromium）。
// 覆盖：注册/登录 → 多企业多角色邀请与切换 → 合同 UI 草稿/费率附件映射/送审/复核/发布 →
//       新关系路径导入/复算/建案/送审/复核/登记/回执/到账/冲正/再次到账/结案 →
//       原版 UPS 旧数据集路径导入/运行/建案/回执/到账/结案 → 历史记录 →
//       多租户隔离/原件保护/只读角色 → 1366 与 390 页面可用（无横向溢出）。
// 用法：node scripts/v3/e2e-delivery.mjs --base http://127.0.0.1:18099 --out reports/v3-microservices/V3-06/A/browser --synthetic work/v3/synthetic
import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { randomUUID } from 'node:crypto';
import { execFileSync } from 'node:child_process';

const args = process.argv.slice(2);
const arg = (name, fallback) => {
  const index = args.indexOf('--' + name);
  return index >= 0 && args[index + 1] ? args[index + 1] : fallback;
};
const base = arg('base', 'http://127.0.0.1:18099').replace(/\/+$/, '');
const out = path.resolve(arg('out', 'work/v3/e2e'));
const synthetic = path.resolve(arg('synthetic', 'work/v3/synthetic'));
fs.mkdirSync(out, { recursive: true });

let chromium;
try {
  ({ chromium } = await import('playwright'));
} catch {
  ({ chromium } = await import(pathToFileURL(path.resolve('work/browser/node_modules/playwright/index.mjs')).href));
}

const suffix = randomUUID().replace(/-/g, '').slice(0, 8);
const password = 'V3e2e-passw0rd!';
const orgName = `V3 企业甲-${suffix}`;
const otherOrgName = `V3 企业乙-${suffix}`;
const contractNo = `V3E2E-${suffix}`;
const terms = {
  carrier: 'CN', contract: contractNo, route: 'CN-US', service: 'STANDARD_PARCEL', currency: 'CNY',
  from: '2026-10-01', through: '2026-10-31', divisor: 5000, dimensionUnit: 'CM', weightUnit: 'G',
  firstGrams: 500, stepGrams: 100, firstCents: 5600, stepCents: 400, remoteAuthorized: true,
  remoteCondition: '仅当仓库运单标记允许偏远费且运单未取消时收取。', remoteFeeCents: 1200, peakBps: 800,
  peakBase: 'WEIGHT_SUBTOTAL', peakBillingMode: 'BUNDLED_IN_BASE', rounding: 'STEP_CEIL_HALF_UP'
};
const accounts = {
  owner: `v3o_${suffix}`, reviewer: `v3r_${suffix}`, logistics: `v3l_${suffix}`, cashier: `v3c_${suffix}`,
  viewer: `v3v_${suffix}`, other: `v3b_${suffix}`
};
const report = {
  base, out, synthetic, suffix, contractNo, accounts, steps: [], checks: {}, overflows: {}, screenshots: [],
  pageErrors: [], ok: false
};
const save = () => fs.writeFileSync(path.join(out, 'evidence.json'), JSON.stringify(report, null, 2));
save();

const browser = await chromium.launch();
const contexts = [];
async function newPage(label, viewport = { width: 1366, height: 900 }) {
  const context = await browser.newContext({ locale: 'zh-CN', viewport });
  contexts.push(context);
  const page = await context.newPage();
  page.setDefaultTimeout(25000);
  page.on('pageerror', error => report.pageErrors.push(`${label}: ${error.message}`));
  return page;
}
async function shot(page, name) {
  const file = path.join(out, name);
  await page.screenshot({ path: file, fullPage: true });
  report.screenshots.push(name);
  save();
}
async function waitText(page, text, timeout = 30000) {
  await page.waitForFunction(t => document.body.innerText.includes(t), text, { timeout });
}
async function waitDetail(page, texts, timeout = 30000) {
  await page.waitForFunction(list => {
    const text = document.querySelector('#case-detail')?.innerText || '';
    return list.every(item => text.includes(item));
  }, texts, { timeout });
}
async function registerAndLogin(page, username) {
  await page.goto(base + '/login', { waitUntil: 'networkidle' });
  await page.getByText('立即注册').click();
  for (const [key, value] of Object.entries({ username, password, confirmPassword: password })) {
    await page.locator('[name=' + key + ']').fill(value);
  }
  await page.getByRole('button', { name: '注册', exact: true }).click();
  await page.getByText('注册成功，请输入密码登录。').waitFor();
  await page.locator('[name=password]').fill(password);
  await page.getByRole('button', { name: '登录', exact: true }).click();
  await waitText(page, '开始第一次运费核验', 30000);
}
async function orgForm(page, buttonText) {
  return page.locator('form', { has: page.getByRole('button', { name: buttonText }) });
}
async function createOrg(page, name) {
  await page.goto(base + '/organizations', { waitUntil: 'networkidle' });
  const form = await orgForm(page, '创建并切换');
  await form.locator('input[name=name]').fill(name);
  await Promise.all([page.waitForLoadState('networkidle').catch(() => { }), form.locator('button').click()]);
  await waitText(page, name, 20000);
  await page.waitForTimeout(500);
}
async function invite(page, username, role) {
  const form = await orgForm(page, '生成邀请码');
  const previous = await page.locator('#invite').innerText();
  await form.locator('input[name=username]').fill(username);
  await form.locator('select[name=role]').selectOption(role);
  await form.locator('button').click();
  await page.waitForFunction(prev => {
    const text = document.querySelector('#invite')?.textContent || '';
    return /邀请码\s+\S+/.test(text) && text !== prev;
  }, previous, { timeout: 20000 });
  const text = await page.locator('#invite').innerText();
  const code = text.match(/邀请码\s+(\S+)/)[1];
  report.steps.push(`invite ${role}`);
  return code;
}
async function joinOrg(page, code, name) {
  await page.goto(base + '/organizations', { waitUntil: 'networkidle' });
  const form = await orgForm(page, '加入并切换');
  await form.locator('input[name=code]').fill(code);
  await form.locator('button').click();
  try {
    await waitText(page, name, 20000);
  } catch (error) {
    const body = await page.locator('body').innerText();
    throw new Error(`加入企业失败：${error.message} page=${body.slice(-300).replace(/\n/g, ' | ')}`);
  }
  await page.waitForTimeout(600);
}
async function overflowCheck(page, label, width, height) {
  if (width !== 1366 || height !== 900) await page.setViewportSize({ width, height });
  await page.waitForTimeout(300);
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
  report.overflows[`${label}-${width}`] = overflow;
  if (overflow > 1) throw new Error(`${label} ${width} 横向溢出 ${overflow}px`);
  return overflow;
}
async function act(page, op) {
  await page.locator(`form[data-op=${op}] button`).click();
}

try {
  // ---------- 1. 普通账号注册登录 ----------
  const owner = await newPage('owner');
  const reviewer = await newPage('reviewer');
  const logistics = await newPage('logistics');
  const cashier = await newPage('cashier');
  const viewer = await newPage('viewer');
  const other = await newPage('other');
  for (const [role, username] of Object.entries(accounts)) {
    const page = { owner, reviewer, logistics, cashier, viewer, other }[role];
    await registerAndLogin(page, username);
  }
  report.steps.push('6 ordinary accounts registered+logged in');

  // ---------- 2. 多企业多角色 ----------
  await createOrg(owner, orgName);
  const codes = {
    reviewer: await invite(owner, accounts.reviewer, 'REVIEWER'),
    logistics: await invite(owner, accounts.logistics, 'LOGISTICS'),
    cashier: await invite(owner, accounts.cashier, 'CASHIER'),
    viewer: await invite(owner, accounts.viewer, 'VIEWER')
  };
  await joinOrg(reviewer, codes.reviewer, orgName);
  await joinOrg(logistics, codes.logistics, orgName);
  await joinOrg(cashier, codes.cashier, orgName);
  await joinOrg(viewer, codes.viewer, orgName);
  await createOrg(other, otherOrgName);
  report.checks.orgMultiRole = true;
  report.steps.push('org A created with MANAGER/REVIEWER/LOGISTICS/CASHIER/VIEWER; org B created');

  // ---------- 3. 合同 UI：物流起草 → 费率附件提取映射 → 送审 → 审核复核 → 管理员发布 ----------
  await logistics.goto(base + '/tariffs', { waitUntil: 'networkidle' });
  await logistics.locator('#tariff').waitFor();
  for (const [key, value] of Object.entries(terms)) {
    const field = logistics.locator(`#tariff [name=${key}]`);
    const tag = await field.evaluate(el => el.tagName);
    if (tag === 'SELECT') await field.selectOption(String(value));
    else await field.fill(String(value));
  }
  await logistics.locator('#tariff button').click();
  await logistics.waitForFunction(n => [...document.querySelectorAll('tbody tr')].some(tr => tr.innerText.includes(n)), contractNo, { timeout: 30000 });
  const versionId = await logistics.locator('tr', { hasText: contractNo }).locator('[data-rates]').first().getAttribute('data-rates');
  report.contractVersionId = versionId;
  await logistics.locator('tr', { hasText: contractNo }).locator('[data-rates]').first().click();
  await logistics.locator('#rateUpload').waitFor();
  await logistics.locator('#rateUpload input[name=file]').setInputFiles(path.join(synthetic, 'demo', 'rate-attachment.xlsx'));
  await logistics.locator('#rateUpload button').click();
  await logistics.locator('button.rate-cell[data-rate-row="2"][data-rate-col="1"]').waitFor({ timeout: 40000 });
  const mappings = [['divisor', '体积除数', 1], ['firstGrams', '首重克数', 2], ['firstCents', '首重价格（分）', 3], ['stepGrams', '续重克数', 4], ['stepCents', '续重价格（分）', 5], ['remoteFeeCents', '偏远费（分）', 6], ['peakBps', '旺季费率（基点）', 7]];
  for (const [field, label, col] of mappings) {
    await logistics.locator(`button.rate-cell[data-rate-row="2"][data-rate-col="${col}"]`).click();
    await logistics.locator('#rateAttachments select[name=rateField]').selectOption(field);
    await logistics.locator('#rateMap').click();
    await logistics.waitForFunction(l => document.querySelector('#rateStatus')?.textContent.startsWith('已确认') && document.querySelector('#rateMappings')?.innerText.includes(l), label, { timeout: 20000 });
    await logistics.waitForTimeout(250);
  }
  const rateMappingsText = await logistics.locator('#rateMappings').innerText();
  if (rateMappingsText.includes('尚未确认')) throw new Error('费率附件仍有未确认映射');
  await logistics.locator(`[data-submit="${versionId}"]`).click();
  await logistics.waitForFunction(n => [...document.querySelectorAll('tbody tr')].some(tr => tr.innerText.includes(n) && tr.innerText.includes('待审核')), contractNo, { timeout: 20000 });
  await reviewer.goto(base + '/tariffs', { waitUntil: 'networkidle' });
  await reviewer.locator(`[data-approve="${versionId}"]`).waitFor({ timeout: 20000 });
  await reviewer.locator(`[data-approve="${versionId}"]`).click();
  await reviewer.waitForFunction(n => [...document.querySelectorAll('tbody tr')].some(tr => tr.innerText.includes(n) && tr.innerText.includes('已复核')), contractNo, { timeout: 20000 });
  await owner.goto(base + '/tariffs', { waitUntil: 'networkidle' });
  await owner.locator(`[data-release="${versionId}"]`).waitFor({ timeout: 20000 });
  await owner.locator(`[data-release="${versionId}"]`).click();
  await owner.waitForFunction(n => [...document.querySelectorAll('tbody tr')].some(tr => tr.innerText.includes(n) && tr.innerText.includes('已发布')), contractNo, { timeout: 20000 });
  report.checks.contractUiPublished = true;
  report.steps.push('contract draft + rate attachment extraction/mapping + submit + review + publish (UI)');
  await owner.setViewportSize({ width: 1366, height: 900 });
  await owner.goto(base + '/tariffs', { waitUntil: 'networkidle' });
  await overflowCheck(owner, 'tariffs', 1366, 900);
  await shot(owner, '01-tariffs-1366.png');
  await overflowCheck(owner, 'tariffs', 390, 844);
  await shot(owner, '02-tariffs-390.png');
  await owner.setViewportSize({ width: 1366, height: 900 });

  // ---------- 4. 新关系路径：导入/复算/建案/回执/到账/冲正/再次到账/结案 ----------
  await logistics.goto(base + '/relations', { waitUntil: 'networkidle' });
  await logistics.locator('#relation-form').waitFor();
  await logistics.locator('#relation-form [name=name]').fill(`V3E2E 关系复算 ${suffix}`);
  await logistics.locator('#relation-form [name=contractKey]').selectOption(`CN|${contractNo}`);
  await logistics.setInputFiles('#relation-form input[name=warehouse]', path.join(synthetic, 'demo', 'warehouse.csv'));
  await logistics.setInputFiles('#relation-form input[name=bills]', path.join(synthetic, 'demo', 'bills.csv'));
  await logistics.locator('#relation-submit').click();
  await logistics.waitForFunction(() => document.querySelector('#relation-preview')?.textContent.includes('票运单'), null, { timeout: 30000 });
  await logistics.locator('#relation-submit').click();
  await logistics.waitForURL(/\/relations\?input=/, { timeout: 60000 });
  const relationUrl = logistics.url();
  await logistics.waitForFunction(() => {
    const panel = document.querySelector('#relation-detail');
    return panel && panel.innerText.includes('可建案的已确认差额');
  }, null, { timeout: 240000 });
  const eligibleText = await logistics.locator('#relation-detail').innerText();
  if (!eligibleText.includes('9.12')) throw new Error('关系复算可建案差额缺少 9.12');
  report.checks.relationEligible912 = true;
  await overflowCheck(logistics, 'relations', 1366, 900);
  await shot(logistics, '03-relations-1366.png');
  await overflowCheck(logistics, 'relations', 390, 844);
  await shot(logistics, '04-relations-390.png');
  await logistics.setViewportSize({ width: 1366, height: 900 });
  await logistics.locator('.case-form', { has: logistics.locator('input[name=amount][value="9.12"]') }).locator('button').click();
  await logistics.waitForURL(/\/cases\?case=/, { timeout: 30000 });
  const caseUrl = logistics.url();
  const caseId = new URL(caseUrl).searchParams.get('case');
  report.caseId = caseId;
  await waitText(logistics, '案件处理', 30000);
  if (!(await logistics.locator('#case-detail').innerText()).includes('草稿')) throw new Error('新案件初始状态不是草稿');
  await act(logistics, 'submit');
  await waitDetail(logistics, ['待复核']);
  await reviewer.goto(caseUrl, { waitUntil: 'networkidle' });
  await waitText(reviewer, '案件处理');
  await act(reviewer, 'approve');
  await waitDetail(reviewer, ['已批准']);
  await reviewer.locator('form[data-op=register] input[name=reference]').fill(`REG-${suffix}`);
  await act(reviewer, 'register');
  await waitDetail(reviewer, ['已登记', '登记占用']);
  await reviewer.locator('form[data-op=decision] input[name=reference]').fill(`ACK-${suffix}`);
  await reviewer.locator('form[data-op=decision] input[name=accepted]').fill('8.00');
  await reviewer.locator('form[data-op=decision] input[name=note]').fill('承运商认可 8 元，驳回 1.12');
  await act(reviewer, 'decision');
  await reviewer.waitForFunction(() => {
    const text = document.querySelector('#case-detail')?.innerText || '';
    return text.includes('8.00') && text.includes('1.12');
  }, null, { timeout: 20000 });
  const decisionText = await reviewer.locator('#case-detail').innerText();
  if (!decisionText.includes('8.00') || !decisionText.includes('1.12')) throw new Error('回执认可/驳回金额未体现');
  await cashier.goto(caseUrl, { waitUntil: 'networkidle' });
  await waitText(cashier, '案件处理');
  await cashier.locator('form[data-op=payments] input[name=reference]').fill(`PAY1-${suffix}`);
  await cashier.locator('form[data-op=payments] input[name=amount]').fill('5.00');
  await cashier.locator('form[data-op=payments] input[name=note]').fill('首笔到账');
  await act(cashier, 'payments');
  await cashier.waitForFunction(() => (document.querySelector('#case-detail')?.innerText || '').includes('5.00'), null, { timeout: 20000 });
  await reviewer.goto(caseUrl, { waitUntil: 'networkidle' });
  await waitText(reviewer, '案件处理');
  await reviewer.locator('form[data-op=close] input[name=reason]').fill('提前结案');
  await reviewer.locator('form[data-op=close] button').click();
  await waitText(reviewer, '净到账与认可金额不一致');
  report.checks.partialCloseBlocked = true;
  await cashier.goto(caseUrl, { waitUntil: 'networkidle' });
  await waitText(cashier, '案件处理');
  await cashier.locator('form[data-op=payments] input[name=reference]').fill(`PAY2-${suffix}`);
  await cashier.locator('form[data-op=payments] input[name=amount]').fill('3.00');
  await cashier.locator('form[data-op=payments] input[name=note]').fill('第二笔到账');
  await act(cashier, 'payments');
  await waitDetail(cashier, ['3.00']);
  await reviewer.goto(caseUrl, { waitUntil: 'networkidle' });
  await waitText(reviewer, '案件处理');
  await reviewer.locator('form[data-op=close] input[name=reason]').fill('全部收齐');
  await reviewer.locator('form[data-op=close] button').click();
  await waitDetail(reviewer, ['已结案']);
  if (!(await reviewer.locator('#case-detail').innerText()).includes('登记占用')) throw new Error('结案后登记占用丢失');
  await cashier.goto(caseUrl, { waitUntil: 'networkidle' });
  await waitText(cashier, '案件处理');
  await cashier.locator(`tr:has-text("PAY2-${suffix}") details summary`).click();
  await cashier.locator(`tr:has-text("PAY2-${suffix}") input[name=amount]`).fill('3.00');
  await cashier.locator(`tr:has-text("PAY2-${suffix}") input[name=reference]`).fill(`REV-${suffix}`);
  await cashier.locator(`tr:has-text("PAY2-${suffix}") input[name=note]`).fill('承运商退回 3 元');
  await cashier.locator(`tr:has-text("PAY2-${suffix}") form button`).click();
  await waitDetail(cashier, ['处理中']);
  const reopenedText = await cashier.locator('#case-detail').innerText();
  if (!reopenedText.includes('5.00') || !reopenedText.includes('3.00')) throw new Error('冲正后余额 3.00 未体现');
  await cashier.locator('form[data-op=payments] input[name=reference]').fill(`PAY3-${suffix}`);
  await cashier.locator('form[data-op=payments] input[name=amount]').fill('3.00');
  await cashier.locator('form[data-op=payments] input[name=note]').fill('重新到账');
  await act(cashier, 'payments');
  await waitDetail(cashier, ['0.00']);
  await reviewer.goto(caseUrl, { waitUntil: 'networkidle' });
  await waitText(reviewer, '案件处理');
  await reviewer.locator('form[data-op=close] input[name=reason]').fill('再次收齐');
  await reviewer.locator('form[data-op=close] button').click();
  await waitDetail(reviewer, ['已结案']);
  report.checks.relationCaseLifecycle = true;
  report.steps.push('relation path: import→recalc→case→submit→approve→register→decision→payment→blocked close→payment→close→reversal→re-payment→close');
  await overflowCheck(reviewer, 'case', 1366, 900);
  await shot(reviewer, '05-case-closed-1366.png');
  await overflowCheck(reviewer, 'case', 390, 844);
  await shot(reviewer, '06-case-closed-390.png');
  await reviewer.setViewportSize({ width: 1366, height: 900 });

  // ---------- 5. 原版 UPS 旧数据集路径（LEGACY 案件） ----------
  await logistics.goto(base + '/upload', { waitUntil: 'networkidle' });
  await logistics.getByRole('button', { name: '导入 UPS 合成样例' }).click();
  await logistics.waitForURL(/\/tasks\?dataset=/, { timeout: 60000 });
  await logistics.getByRole('button', { name: '运行对账' }).waitFor({ timeout: 20000 });
  await logistics.getByRole('button', { name: '运行对账' }).click();
  await logistics.getByText('查看结果').first().waitFor({ timeout: 240000 });
  await logistics.getByText('查看结果').first().click();
  await logistics.waitForURL(/\/results\?run=/, { timeout: 30000 });
  const legacyRun = new URL(logistics.url()).searchParams.get('run');
  await waitText(logistics, '核验明细', 30000);
  const queueResponse = await logistics.request.get(`${base}/api/queue/${legacyRun}/page?limit=50&offset=0`);
  if (queueResponse.status() !== 200) throw new Error('队列读取失败 ' + queueResponse.status());
  const queue = await queueResponse.json();
  const candidate = (queue.rows || []).find(row => Number(row.recoverable) > 0);
  if (!candidate) throw new Error('UPS 合成数据集没有可申诉运单');
  const tracking = candidate.trackingId;
  report.checks.legacyDatasetRecoverable = true;
  report.legacy = { run: legacyRun, tracking, recoverable: candidate.recoverable };
  await overflowCheck(logistics, 'results', 1366, 900);
  await shot(logistics, '07-results-1366.png');
  await overflowCheck(logistics, 'results', 390, 844);
  await shot(logistics, '08-results-390.png');
  await logistics.setViewportSize({ width: 1366, height: 900 });
  const shipmentUrl = `${base}/shipments/${legacyRun}/${encodeURIComponent(tracking)}`;
  await logistics.goto(shipmentUrl, { waitUntil: 'networkidle' });
  await logistics.getByRole('button', { name: '创建复核记录' }).click();
  await logistics.locator('textarea[name=draft]').waitFor({ timeout: 20000 });
  await logistics.locator('textarea[name=draft]').fill(`请核查运单 ${tracking} 的计费差异，按合成样例合同复核。`);
  await logistics.getByRole('button', { name: '保存草稿' }).click();
  await logistics.waitForLoadState('networkidle').catch(() => { });
  await logistics.waitForTimeout(500);
  await reviewer.goto(shipmentUrl, { waitUntil: 'networkidle' });
  await reviewer.getByRole('button', { name: '确认并登记提交' }).click();
  await reviewer.waitForLoadState('networkidle').catch(() => { });
  await reviewer.waitForTimeout(500);
  const search = await reviewer.request.get(`${base}/api/cases/search?tracking=${encodeURIComponent(tracking)}&limit=5`);
  const found = await search.json();
  const legacyCase = (found.items || []).find(item => item.case_source === 'LEGACY') || (found.items || [])[0];
  if (!legacyCase) throw new Error('LEGACY 案件未创建');
  const legacyCaseId = legacyCase.id;
  report.legacy.caseId = legacyCaseId;
  await reviewer.goto(base + '/recovery', { waitUntil: 'networkidle' });
  const reviewerSettlement = reviewer.locator('details.settlement', { hasText: tracking });
  await reviewerSettlement.first().waitFor({ timeout: 20000 });
  await reviewerSettlement.first().locator('summary').first().click();
  const decisionForm = reviewerSettlement.first().locator('form[data-op=decision]');
  if (await decisionForm.count()) {
    await decisionForm.locator('input[name=amount]').fill(String(report.legacy.recoverable));
    await decisionForm.locator('input[name=reference]').fill(`CAR-${suffix}`);
    await decisionForm.locator('input[name=note]').fill('全额认可');
    await decisionForm.locator('button').click();
    await reviewer.waitForFunction(() => (document.querySelector('#message')?.textContent || '').includes('已登记'), null, { timeout: 20000 });
  }
  await cashier.goto(base + '/recovery', { waitUntil: 'networkidle' });
  const cashierSettlement = cashier.locator('details.settlement', { hasText: tracking });
  await cashierSettlement.first().waitFor({ timeout: 20000 });
  await cashierSettlement.first().locator('summary').first().click();
  const paymentForm = cashierSettlement.first().locator('form[data-op=payment]');
  if (await paymentForm.count()) {
    const remaining = Number(await paymentForm.locator('input[name=amount]').getAttribute('max'));
    await paymentForm.locator('input[name=amount]').fill(remaining.toFixed(2));
    await paymentForm.locator('input[name=reference]').fill(`PAY-L-${suffix}`);
    await paymentForm.locator('input[name=note]').fill('LEGACY 到账');
    await paymentForm.locator('button').click();
    await cashier.waitForFunction(() => (document.querySelector('#message')?.textContent || '').includes('已登记'), null, { timeout: 20000 });
  }
  await overflowCheck(cashier, 'recovery', 1366, 900);
  await shot(cashier, '09-recovery-1366.png');
  await overflowCheck(cashier, 'recovery', 390, 844);
  await shot(cashier, '10-recovery-390.png');
  await cashier.setViewportSize({ width: 1366, height: 900 });
  await reviewer.goto(`${base}/cases?case=${legacyCaseId}`, { waitUntil: 'networkidle' });
  await waitText(reviewer, '案件处理', 30000);
  if (await reviewer.locator('form[data-op=close]').count()) {
    await reviewer.locator('form[data-op=close] input[name=reason]').fill('LEGACY 全额到账结案');
    await reviewer.locator('form[data-op=close] button').click();
  }
  await waitText(reviewer, '已结案', 30000);
  report.checks.legacyCaseLifecycle = true;
  report.steps.push('legacy UPS dataset path: import sample→run→results→open case→draft→submit→decision→payment→close');
  await reviewer.goto(base + '/history', { waitUntil: 'networkidle' });
  const historyText = await reviewer.locator('body').innerText();
  if (!historyText.includes('函件')) throw new Error('历史记录缺少函件列');
  report.checks.historyPage = true;
  await overflowCheck(reviewer, 'history', 390, 844);
  await shot(reviewer, '11-history-390.png');
  await reviewer.setViewportSize({ width: 1366, height: 900 });

  // ---------- 6. 多租户隔离与原件保护 ----------
  await other.goto(base + '/cases', { waitUntil: 'networkidle' });
  await other.waitForTimeout(800);
  const otherCasesText = await other.locator('body').innerText();
  if (otherCasesText.includes(`V3E2E 关系复算 ${suffix}`)) throw new Error('企业乙看到了企业甲的案件');
  const otherCaseResp = await other.request.get(`${base}/api/cases/${caseId}`);
  const otherSearchResp = await other.request.get(`${base}/api/cases/search?q=${encodeURIComponent(contractNo)}&limit=5`);
  const otherSearch = await otherSearchResp.json();
  const otherQueueResp = await other.request.get(`${base}/api/queue/${legacyRun}/page?limit=10&offset=0`);
  const otherTariffResp = await other.request.get(`${base}/api/tariffs/search?contract=${encodeURIComponent(contractNo)}&offset=0&limit=25`);
  const otherTariff = await otherTariffResp.json();
  const attachmentsResp = await owner.request.get(`${base}/api/tariffs/${versionId}/attachments`);
  const attachments = await attachmentsResp.json();
  const attachmentId = (Array.isArray(attachments) ? attachments : attachments.items || [])[0]?.id;
  if (!attachmentId) throw new Error('读取费率附件列表失败');
  const ownerSource = await owner.request.get(`${base}/api/tariffs/attachments/${attachmentId}/source`);
  const otherSource = await other.request.get(`${base}/api/tariffs/attachments/${attachmentId}/source`);
  const isolation = {
    otherCaseStatus: otherCaseResp.status(), otherCaseSearchTotal: otherSearch.total,
    otherQueueStatus: otherQueueResp.status(), otherTariffTotal: otherTariff.total,
    ownerSourceStatus: ownerSource.status(), otherSourceStatus: otherSource.status()
  };
  report.isolation = isolation;
  const isolated = otherCaseResp.status() !== 200 && (otherSearch.total === 0 || !(otherSearch.items || []).length)
    && otherQueueResp.status() !== 200 && (otherTariff.total === 0 || !(otherTariff.items || []).length)
    && ownerSource.status() === 200 && otherSource.status() !== 200;
  report.checks.multiTenantAndOriginalProtection = isolated;
  if (!isolated) throw new Error('多租户或原件保护断言失败 ' + JSON.stringify(isolation));
  report.steps.push('multi-tenant isolation + original protection (cross-tenant denied)');

  // ---------- 7. 只读角色 ----------
  await viewer.goto(caseUrl, { waitUntil: 'networkidle' });
  await waitText(viewer, '案件处理', 30000);
  const viewerActions = await viewer.locator('.case-action').count();
  await viewer.goto(base + '/relations', { waitUntil: 'networkidle' });
  await viewer.waitForTimeout(600);
  const viewerRelationForm = await viewer.locator('#relation-form').count();
  await viewer.goto(base + '/tariffs', { waitUntil: 'networkidle' });
  await viewer.waitForTimeout(600);
  const viewerTariffForm = await viewer.locator('#tariff').count();
  report.checks.viewerReadonly = viewerActions === 0 && viewerRelationForm === 0 && viewerTariffForm === 0;
  report.viewer = { viewerActions, viewerRelationForm, viewerTariffForm };
  if (!report.checks.viewerReadonly) throw new Error('只读角色出现可写控件 ' + JSON.stringify(report.viewer));
  await overflowCheck(viewer, 'case-viewer', 390, 844);
  await shot(viewer, '12-viewer-readonly-390.png');
  await viewer.setViewportSize({ width: 1366, height: 900 });

  // ---------- 8. 组织页与工作台 1366/390 ----------
  await owner.goto(base + '/organizations', { waitUntil: 'networkidle' });
  await overflowCheck(owner, 'organizations', 1366, 900);
  await overflowCheck(owner, 'organizations', 390, 844);
  await shot(owner, '13-organizations-390.png');
  await owner.setViewportSize({ width: 1366, height: 900 });
  await overflowCheck(owner, 'home', 1366, 900);

  report.checks.noPageErrors = report.pageErrors.length === 0;
  if (report.pageErrors.length) throw new Error('页面脚本错误: ' + report.pageErrors.join(' | '));
  report.ok = true;
} catch (error) {
  report.error = String(error && error.stack || error);
} finally {
  for (const context of contexts) { try { await context.close(); } catch { } }
  await browser.close();
}
try { report.commit = execFileSync('git', ['rev-parse', '--short', 'HEAD'], { encoding: 'utf8' }).trim(); } catch { }
save();
console.log(JSON.stringify({ ok: report.ok, error: report.error, checks: report.checks, steps: report.steps.length, overflows: report.overflows }));
if (!report.ok) process.exitCode = 1;
