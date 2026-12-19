// Mindustry 桥接面板：显示连接、当前局面和诊断。纯 DOM，不 import Node 模块。

const bundle = {
  panels: {
    bridge: {
      async mount(ctx) {
        const { ui, root } = ctx;
        const sheet = ui.sheet({
          title: 'Mindustry（桥接）',
          en: 'Mindustry bridge',
          desc: '通过游戏内的 Mindustry Bridge 模组读取本地单机局面；工具由桌宠调用。',
        });
        root.appendChild(sheet.el);

        const stats = ui.statgrid();
        const status = ui.msgline();
        const err = ui.msgline();
        const bar = ui.rowbar();
        const refreshBtn = ui.button('刷新', { onClick: () => void act() });
        bar.append(refreshBtn);
        sheet.body.append(stats, status, err, bar);

        const gameText = (s) => {
          const value = s?.health?.gameState ?? s?.state?.game?.state ?? '—';
          if (value === 'playing') return '游戏中';
          if (value === 'paused') return '暂停';
          if (value === 'menu') return '主菜单';
          return value;
        };

        const render = (s) => {
          const state = s?.state;
          const game = state?.game;
          const core = state?.core;
          const connected = Boolean(s?.connected);
          stats.replaceChildren(
            ui.stat({ k: '连接', v: connected ? '已连接' : '未连接', accent: connected }),
            ui.stat({ k: '游戏', v: gameText(s) }),
            ui.stat({ k: '波次', v: game?.wave ?? s?.health?.wave ?? '—' }),
            ui.stat({ k: '核心', v: core ? `${Math.round(core.health)}/${Math.round(core.maxHealth)}` : '—' }),
            ui.stat({ k: '敌人', v: state?.enemyCount ?? s?.health?.enemies ?? '—' }),
          );
          status.textContent = connected
            ? `${s.base} · ${game?.map ?? s?.health?.map ?? '地图未知'}`
            : '没有找到 Mindustry Bridge：确认游戏已启动，并在 Mods 里启用了 Mindustry Bridge。';
          err.textContent = connected ? '' : (s?.health ? '' : '端口 8095–8099 或端点文件里没有 /health 响应。');
          err.classList.toggle('bad', !connected);
          refreshBtn.disabled = false;
        };

        const load = async () => {
          render(await ctx.invoke('state'));
        };

        const act = async () => {
          const busy = ui.busy('正在刷新 Mindustry 连接…');
          refreshBtn.disabled = true;
          try {
            const s = await ctx.invoke('refresh');
            render(s);
            ui.toast(s?.connected ? '已连接 Mindustry' : '仍未连接 Mindustry', s?.connected ? 'ok' : 'bad');
            await ctx.refresh();
          } catch (e) {
            err.textContent = String(e);
            err.classList.add('bad');
          } finally {
            busy.dispose();
            refreshBtn.disabled = false;
          }
        };

        ctx.interval(() => {
          void load().catch((e) => {
            err.textContent = String(e);
            err.classList.add('bad');
          });
        }, 4000);

        await load();
      },
    },
  },
};

export default bundle;
