# Docker 部署（约定与条目说明）

这份编排是**为未来加服务准备的**。改之前先读下面四条硬约定，
每一条都对应一次真实踩坑。

## 一、机器上不只有这一个项目

`8.134.99.108` 是共享机器，80/443 上还跑着：

| 端口 | 谁在用 |
|---|---|
| 80 / 443 | 宿主机 nginx —— movie 前端、meshcentral 默认站 |
| 9443 | meshcentral 专用 |
| 8888 | 宝塔面板 |
| 18443 / 7000 / 47984+ | frps |

**所以 nginx 永远不进容器。** 它是这台机器唯一的统一入口，
搬进容器会抢掉 `default_server`，把别人的服务一起冲掉。

容器只绑 `127.0.0.1`，对外暴露靠宿主机 nginx 反代。

## 二、端口规划

| 服务 | 容器内 | 宿主机 | 对外 |
|---|---|---|---|
| mysql | 3306 | **13306** | 否（只绑 127.0.0.1） |
| backend | 8081 | **18081** | 否，由 nginx `/api/` 反代 |
| 新增服务 | 照此规律取 **1xxxx** | 1xxxx | 走 nginx location |

宿主机原有一份 MySQL 跑在 3306（宝塔装的），迁移期必须共存，
所以容器用 13306 避开。迁完宿主机那份可以停，但**不要**急着改回 3306 ——
先确认没有别的服务还在连它。

## 三、数据放在 bind mount，不用 named volume

```
/opt/movie/
├── docker-compose.yml     ← 仓库同步过来（build.sh 会覆盖）
├── .env                   ← 密码，600 权限，不进 Git
├── volumes/mysql/         ← MySQL 数据文件（tar 就能备份）
├── app/app.jar            ← 后端 jar，宿主机构建后挂进去
├── data/                  ← CSV 数据源
├── logs/                  ← 日志
└── backup/                ← mysqldump 产物
```

用 bind mount 的理由：能直接 `tar czf` 备份、能进目录看文件、
换机器直接拷。named volume 藏在 `/var/lib/docker/volumes/` 下，备份要绕 docker 命令。

## 四、后端不打包进镜像，挂 jar

jar 有 124MB（onnxruntime 48.6 + tokenizers 17.3 + hanlp 7.6）。
打包进镜像的话每次改代码要传 100MB+ 层；挂载方式换代码只需
`docker compose restart backend`，秒级生效。

构建仍在**宿主机**做（`/opt/movie/deploy/build.sh`），复用已配好的阿里云 Maven 镜像。

## 常用命令

```bash
cd /opt/movie

docker compose ps                    # 状态
docker compose logs -f backend       # 跟日志
docker compose restart backend       # 换 jar 后重启
docker compose up -d                 # 起全栈
docker compose down                  # 停（数据保留在 ./volumes）

docker stats --no-stream             # 内存/CPU 占用
```

## 踩过的两个坑

**1. 挂载点不能嵌套在只读目录下**

```yaml
# ❌ 这样容器起不来
- ./app:/app:ro
- ./data:/app/data:ro
# error mounting ... mkdir /app/data: read-only file system

# ✅ 把 jar 单独挂成文件
- ./app/app.jar:/app/app.jar:ro
- ./data:/app/data:ro
```

**2. `eclipse-temurin` 镜像必须显式写 command**

该镜像的 `ENTRYPOINT` 是 `/__cacert_entrypoint.sh`，
不写 `command` 时它跑完就退出（ExitCode=0），被 `restart: unless-stopped`
无限拉起 —— 表现为容器不停 Restarting、`docker logs` 空白、health 一直 unhealthy。

```yaml
command: ["java", "-jar", "/app/app.jar"]
```

## 内存预算（1870MB 的机器）

| 组件 | 限额 | 实测 |
|---|---|---|
| mysql | 600M | ~372M |
| backend | 900M | ~261M |
| 宿主机其余 | — | ~600M |

总量接近上限，**再加服务要谨慎**。优先考虑降到 512M 限额，
或者提前升级内存规格。ONNX L2 模型不建议在这台机器启用。

## 加新服务的步骤

1. 在 `docker-compose.yml` 加 service，端口按「1xxxx」规律绑 `127.0.0.1`
2. `docker compose up -d <service>`
3. 宿主机 nginx 加一个 `location /xxx/ { proxy_pass http://127.0.0.1:1xxxx/; }`
4. `nginx -t && systemctl reload nginx`
5. commit 到仓库 —— `build.sh` 会把 compose 同步到服务器

第 5 步别忘：**compose 文件在服务器上会被 `git reset --hard` 覆盖**，
只改服务器上的那份，下次部署就丢了。
