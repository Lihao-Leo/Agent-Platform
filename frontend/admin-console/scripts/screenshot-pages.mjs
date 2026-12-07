import { chromium } from 'playwright';

const BASE = 'http://localhost:5173';
const OUT = '/Users/leo/develop/project/SkillGate/docs/images/screenshots';

const PAGES = [
  ['/',                 'admin-overview'],
  ['/executions',       'admin-executions'],
  ['/agents',           'admin-agents'],
  ['/flows',            'admin-flows'],
  ['/agent-sessions',   'admin-chat-sessions'],
  ['/evals',            'admin-evals'],
  ['/mcp',              'admin-mcp'],
  ['/skills',           'admin-skills'],
  ['/models',           'admin-models'],
  ['/consumption',      'admin-consumption'],
  ['/app-keys',         'admin-appkeys'],
  ['/issues',           'admin-issues'],
  ['/alerts',           'admin-alerts'],
  ['/logs',             'admin-logs'],
  ['/audit',            'admin-audit'],
  ['/sysconfig',        'admin-sysconfig'],
  ['/users',            'admin-users'],
];

(async () => {
  const browser = await chromium.launch({ headless: true });
  const ctx = await browser.newContext({
    viewport: { width: 1920, height: 900 },
    locale: 'zh-CN',
  });
  const page = await ctx.newPage();

  // ── 登录 ──
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' });
  await page.waitForTimeout(500);

  // 找到表单输入框（antd Input）
  const inputs = page.locator('.ant-input');
  await inputs.nth(0).fill('admin');
  await inputs.nth(1).fill('Admin@12345');
  await page.locator('button[type="submit"], button:has-text("登 录"), button:has-text("登录")').first().click();
  await page.waitForURL('**', { timeout: 15000 });
  await page.waitForTimeout(1000);
  console.log('✅ 登录成功，当前页面:', page.url());

  // ── 逐页截图 ──
  for (const [route, name] of PAGES) {
    try {
      await page.goto(BASE + route, { waitUntil: 'networkidle', timeout: 15000 });
      await page.waitForTimeout(1200); // 等 antd 渲染稳定
      await page.screenshot({
        path: `${OUT}/${name}.png`,
        fullPage: false,
      });
      console.log(`✅ ${name}.png`);
    } catch (e) {
      console.log(`❌ ${name}: ${e.message.slice(0, 80)}`);
    }
  }

  // ── 画布编排详情（点开第一个编排查看画布）──
  try {
    await page.goto(BASE + '/flows', { waitUntil: 'networkidle', timeout: 15000 });
    await page.waitForTimeout(1000);
    // 点击第一行编排
    const row = page.locator('[data-testid="flows-table"] tbody tr').first();
    await row.click();
    await page.waitForTimeout(1500);
    await page.screenshot({ path: `${OUT}/admin-flows-canvas.png`, fullPage: false });
    console.log('✅ admin-flows-canvas.png（画布视图）');
  } catch (e) {
    console.log('⚠️ canvas detail skip:', e.message.slice(0, 50));
  }

  await browser.close();
  console.log('\n📸 全部截图完成 → docs/images/screenshots/');
})();
