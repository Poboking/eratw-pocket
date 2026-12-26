## 改动内容

<!-- 简述改了什么、为什么改；关联 Issue。 -->

Closes #

## 影响范围

- [ ] Android 壳层 UI / 交互 / 生命周期
- [ ] 资源解包、存储或存档导入导出
- [ ] Mod / 口上包宿主装配
- [ ] 渲染（Canvas 等）或平台适配
- [ ] 构建 / 工具链 / 文档

## 定向验证

<!-- 粘贴跑过的定向测试任务与结果摘要（tests / failures），不要只写 BUILD SUCCESSFUL。 -->

```text
（例如 ./gradlew :app:testDebugUnitTest --tests "*XxxTest*" 与 ./gradlew detekt）
```

## 自查

- [ ] 本次改动属于壳层职责；若改动游戏语义/内建行为，已在 [Kotera](https://github.com/Poboking/Kotera) 提对应 PR 并在此链接：
- [ ] 新增或修改了玩家可见文案时，已同步对应文案表的 简体中文 / English / 日本語 三档（及对应文案形状测试）
- [ ] 未在仓内加入游戏本体脚本、图片、音频或密钥/上报令牌等敏感配置
