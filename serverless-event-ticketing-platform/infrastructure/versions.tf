terraform {
  required_version = ">= 1.6.0"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }
}
provider "aws" {
  region  = "ap-southeast-2"
  profile = "capstone"
  default_tags {
    tags = { Project = "EventHub", Environment = "dev" }
  }
}
