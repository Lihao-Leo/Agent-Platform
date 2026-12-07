const { chromium } = require('@playwright/test');
const path = require('path');
const fs = require('fs');

const BASE = 'http://localhost:5173';
const OUT = path.resolve(__dirname, '../docs/images/screenshots');

// 页面路由 → 截图文件名 → 全页截图
const PAGES = [
  { path: '/',            name: 'admin-overview' },
  { path: '/executions',  name: 'admin-executions' },
  { path: '/agents',      name: 'admin-agents' },
  { path: '/flows',       name: 'admin-flows' },
  { path: '/agent-sessions', name: 'admin-chat-sessions' },
  { path: '/evals',       name: 'admin-evals' },
  { path: '/mcp',         name: 'admin-mcp' },
  { path: '/skills',      name: 'admin-skills' },
  { path: '/models',      name: 'admin-models' },
  { path: '/consumption', name: 'admin-consumption' },
  { path: '/app-keys',    name: 'admin-appkeys' },
  { path: '/issues',      name: 'admin-issues' },
  { path: '/alerts',      name: 'admin-alerts' },
  { path: '/logs',        name: 'admin-logs' },
  { path: '/audit',       name: 'admin-audit' },
  { path: '/sysconfig',   name: 'admin-sysconfig' },
  { path: '/users',       name: 'admin-users' },
  { path: '/wall',        name: 'admin-wall', fullPage: false },
];

(async () => {
  const browser = await chromium.launch({ headless: true });
  const page = await browser.newPage({ viewport: { width: 1920, height: 900 } });

  // 1) 登录
  await page.goto(BASE + '/login');
  await page.fill('input[type="text"], input[placeholder*="用户名"]', 'admin');
  await page.fill('input[type="password"]', 'Admin@12345');
  await page.click('button[type="submit"], button:has-text("登 录")');
  await page.waitForURL('**/executions**', { timeout: 15000 });
  console.log('✅ 登录成功');

  // 2) 逐页截图
  for (const p of PAGES) {
    try {
      await page.goto(BASE + p.path, { waitUntil: 'networkidle', timeout: 15000 });
      await page.waitForTimeout(800); // 等渲染稳定
      const file = path.join(OUT, p.name + '.png');
      await page.screenshot({ path: file, fullPage: p.fullPage !== false });
      console.log(`✅ ${p.name}.png`);
    } catch (e) {
      console.log(`❌ ${p.name}: ${e.message.slice(0, 60)}`);
    }
  }

  // 3) 暗色模式截图
  try {
    await page.goto(BASE + '/', { waitUntil: 'networkidle' });
    await page.click('[data-testid="theme-toggle"]');
    await page.waitForTimeout(500);
    await page.screenshot({ path: path.join(OUT, 'admin-dark.png'), fullPage: false });
    console.log('✅ admin-dark.png');
    // 切回亮色
    await page.click('[data-testid="theme-toggle"]');
  } catch (e) {
    console.log('⚠️ dark mode skip:', e.message.slice(0, 40));
  }

  await browser.close();
  console.log('\n📸 全部截图完成 → docs/images/screenshots/');
})();
